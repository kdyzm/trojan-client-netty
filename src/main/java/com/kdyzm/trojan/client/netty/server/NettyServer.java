package com.kdyzm.trojan.client.netty.server;

import com.kdyzm.trojan.client.netty.geo.GeoManager;
import com.kdyzm.trojan.client.netty.monitor.JvmApiExecutor;
import com.kdyzm.trojan.client.netty.monitor.JvmMetricsCollector;
import com.kdyzm.trojan.client.netty.monitor.NodeApiExecutor;
import com.kdyzm.trojan.client.netty.monitor.TrafficMonitor;
import com.kdyzm.trojan.client.netty.outbound.OutboundRouter;
import com.kdyzm.trojan.client.netty.proxy.NodeService;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.properties.ConfigUtil;
import com.kdyzm.trojan.client.netty.routing.RuleEngine;
import com.kdyzm.trojan.client.netty.rules.ConfigExecutor;
import com.kdyzm.trojan.client.netty.rules.RoutingRegistry;
import com.kdyzm.trojan.client.netty.rules.RulesStore;
import com.kdyzm.trojan.client.netty.rules.RulesWatcher;
import com.kdyzm.trojan.client.netty.web.AdminHttpHandler;
import com.kdyzm.trojan.client.netty.web.AdminServerInitializer;
import com.kdyzm.trojan.client.netty.web.NodeApiHandler;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * socks5 与 http 两个本地代理端口的服务器。
 * 实现 DisposableBean：Spring 容器关闭（含 JVM shutdown hook）时关闭 accept channel
 * 并优雅停掉三个 EventLoopGroup（含专用于出站连接的 clientWorkGroup）。
 *
 * @author kdyzm
 * @date 2021/5/14
 */
@Component
@Slf4j
public class NettyServer implements DisposableBean {

    private final ConfigProperties configProperties;

    private final ConfigUtil configUtil;

    private final TrafficMonitor trafficMonitor;

    private final JvmMetricsCollector jvmMetrics;

    private final JvmApiExecutor jvmApiExecutor;

    private final RuleEngine ruleEngine;

    private final RulesStore rulesStore;

    private final GeoManager geoManager;

    private final RulesWatcher rulesWatcher;

    private final ConfigExecutor configExecutor;

    private final RoutingRegistry routingRegistry;

    private final OutboundRouter outboundRouter;

    private final NodeService nodeService;

    private final NodeApiExecutor nodeApiExecutor;

    private final NodeApiHandler nodeApiHandler;

    private EventLoopGroup clientWorkGroup;

    private EventLoopGroup bossGroup;

    private EventLoopGroup workerGroup;

    /** 已 bind 的 server channel，destroy 时逐一关闭以解除 closeFuture 阻塞 */
    private final List<Channel> serverChannels = new ArrayList<>();

    public NettyServer(ConfigProperties configProperties, ConfigUtil configUtil,
                       TrafficMonitor trafficMonitor, JvmMetricsCollector jvmMetrics,
                       JvmApiExecutor jvmApiExecutor,
                       RuleEngine ruleEngine, RulesStore rulesStore, GeoManager geoManager,
                       RulesWatcher rulesWatcher, ConfigExecutor configExecutor,
                       RoutingRegistry routingRegistry, OutboundRouter outboundRouter,
                       NodeService nodeService, NodeApiExecutor nodeApiExecutor,
                       NodeApiHandler nodeApiHandler) {
        this.configProperties = configProperties;
        this.configUtil = configUtil;
        this.trafficMonitor = trafficMonitor;
        this.jvmMetrics = jvmMetrics;
        this.jvmApiExecutor = jvmApiExecutor;
        this.ruleEngine = ruleEngine;
        this.rulesStore = rulesStore;
        this.geoManager = geoManager;
        this.rulesWatcher = rulesWatcher;
        this.configExecutor = configExecutor;
        this.routingRegistry = routingRegistry;
        this.outboundRouter = outboundRouter;
        this.nodeService = nodeService;
        this.nodeApiExecutor = nodeApiExecutor;
        this.nodeApiHandler = nodeApiHandler;
    }

    public void start() throws Exception {
        rulesStore.initialize();
        geoManager.initialize();
        rulesWatcher.start();
        clientWorkGroup = new NioEventLoopGroup();
        bossGroup = new NioEventLoopGroup();
        workerGroup = new NioEventLoopGroup();
        ServerBootstrap bootstrap = new ServerBootstrap();
        try {
            bootstrap.group(bossGroup, workerGroup)
                    .channel(NioServerSocketChannel.class)
                    .option(ChannelOption.SO_BACKLOG, 512)
                    .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 1000)
                    .childHandler(new NettyServerInitializer(clientWorkGroup, configProperties, configUtil,
                            trafficMonitor, ruleEngine, outboundRouter));
            ChannelFuture socks5Future = bootstrap.bind(configProperties.getSocks5Port()).sync();
            log.info("socks5 netty server has started on port {}", configProperties.getSocks5Port());
            ChannelFuture httpFuture = bootstrap.bind(configProperties.getHttpPort()).sync();
            log.info("http netty server has started on port {}", configProperties.getHttpPort());
            serverChannels.add(socks5Future.channel());
            serverChannels.add(httpFuture.channel());
            //端口就绪后再补检/排期：使用“本地 HTTP 代理”模式时本机代理已可用
            geoManager.startScheduler();
            initializeActiveNodeAsync();
            startMonitorServer();
            socks5Future.channel().closeFuture().sync();
            httpFuture.channel().closeFuture().sync();
        } finally {
            if (bossGroup != null) {
                bossGroup.shutdownGracefully();
            }
            if (workerGroup != null) {
                workerGroup.shutdownGracefully();
            }
        }
    }

    /**
     * 初始化当前激活节点：放到节点 API 执行器异步执行，避免启动 sing-box 内核阻塞代理端口就绪；
     * 执行器未注入时（测试/兼容场景）同步执行兜底。
     */
    private void initializeActiveNodeAsync() {
        if (nodeService == null) {
            return;
        }
        if (nodeApiExecutor == null) {
            nodeService.initializeActive();
            return;
        }
        try {
            nodeApiExecutor.execute(() -> {
                try {
                    nodeService.initializeActive();
                } catch (RuntimeException e) {
                    log.warn("异步初始化当前节点失败（不影响代理启动）: {}", e.getMessage());
                }
            });
        } catch (RuntimeException e) {
            log.warn("提交当前节点初始化任务失败，改为同步执行: {}", e.getMessage());
            nodeService.initializeActive();
        }
    }

    /**
     * 启动监控端口（独立 ServerBootstrap 复用 boss/workerGroup）。
     * bind 失败仅告警停用监控，不影响代理主服务。
     */
    private void startMonitorServer() {
        if (!configProperties.isMonitorEnabled()) {
            log.info("monitor server is disabled");
            return;
        }
        try {
            AdminHttpHandler adminHandler = new AdminHttpHandler(trafficMonitor, jvmMetrics,
                    jvmApiExecutor, rulesStore, geoManager, configExecutor, routingRegistry,
                    nodeApiHandler);
            ServerBootstrap monitorBootstrap = new ServerBootstrap();
            monitorBootstrap.group(bossGroup, workerGroup)
                    .channel(NioServerSocketChannel.class)
                    .childHandler(new AdminServerInitializer(adminHandler));
            ChannelFuture future = monitorBootstrap.bind(
                    new InetSocketAddress(configProperties.getMonitorHost(),
                            configProperties.getMonitorPort())).sync();
            serverChannels.add(future.channel());
            log.info("monitor/admin server has started on {}:{}", configProperties.getMonitorHost(),
                    configProperties.getMonitorPort());
        } catch (Exception e) {
            log.warn("monitor/admin server 启动失败（不影响代理服务）: {}:{}",
                    configProperties.getMonitorHost(), configProperties.getMonitorPort(), e);
        }
    }

    /**
     * Spring 容器关闭回调（shutdown hook 触发 ctx.close 时执行）：
     * 关闭 accept channel 使 start() 的 closeFuture sync 返回，再停掉出站连接专用线程组
     */
    @Override
    public void destroy() {
        log.info("netty server is shutting down ......");
        rulesWatcher.close();
        geoManager.close();
        for (Channel serverChannel : serverChannels) {
            serverChannel.close();
        }
        if (clientWorkGroup != null) {
            clientWorkGroup.shutdownGracefully();
        }
    }
}
