package com.kdyzm.trojan.client.netty.inbound;

import com.kdyzm.trojan.client.netty.encoder.TrojanRequestEncoder;
import com.kdyzm.trojan.client.netty.monitor.ConnectionTrafficHandler;
import com.kdyzm.trojan.client.netty.monitor.TrafficCounter;
import com.kdyzm.trojan.client.netty.routing.RoutingDecision;
import com.kdyzm.trojan.client.netty.routing.RuleEngine;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.util.SslUtil;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.*;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.socksx.v5.*;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * SOCKS5 CONNECT 命令处理：经 RuleEngine 异步决策后建立出站连接。
 * 收敛后的线程模型（Phase 2）：客户端 pipeline 增删与 relay 激活全部经由
 * 客户端 channel 的 eventLoop 串行执行，杜绝跨线程 pipeline 竞态。
 *
 * @author kdyzm
 * @date 2021-04-23
 */
@Slf4j
@AllArgsConstructor
public class Socks5CommandRequestInboundHandler extends SimpleChannelInboundHandler<DefaultSocks5CommandRequest> {

    /**
     * 出站连接超时时间，与 http 代理路径保持一致
     */
    private static final int CONNECT_TIMEOUT_MILLIS = 2000;

    private EventLoopGroup eventExecutors;

    private RuleEngine ruleEngine;

    private ConfigProperties configProperties;

    private RelayHandler relayHandler;

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, DefaultSocks5CommandRequest msg) throws Exception {
        Socks5AddressType socks5AddressType = msg.dstAddrType();
        if (!msg.type().equals(Socks5CommandType.CONNECT)) {
            //仅支持 CONNECT；UDP ASSOCIATE / BIND 等命令无法处理，明确拒绝并关闭连接
            log.warn("不支持的 SOCKS5 命令类型: {}", msg.type());
            DefaultSocks5CommandResponse response = new DefaultSocks5CommandResponse(
                    Socks5CommandStatus.COMMAND_UNSUPPORTED, Socks5AddressType.IPv4);
            ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
            return;
        }
        //DefaultSocks5CommandRequest 非引用计数对象，可安全在异步回调中继续使用
        final String dstAddr = msg.dstAddr();
        final int dstPort = msg.dstPort();
        //统一决策（可能异步，如触发 DNS）：回调必须回跳到客户端 eventLoop 再操作 pipeline
        ruleEngine.decide(dstAddr, dstPort).whenComplete((decision, error) ->
                ctx.executor().execute(() -> {
                    if (error != null) {
                        log.warn("路由决策失败: host={}, error={}", dstAddr, error.getMessage());
                        onConnectFailure(ctx, socks5AddressType, dstAddr, dstPort);
                        return;
                    }
                    handleDecision(ctx, msg, socks5AddressType, decision);
                }));
    }

    private void handleDecision(ChannelHandlerContext ctx, DefaultSocks5CommandRequest msg,
                                Socks5AddressType socks5AddressType, RoutingDecision decision) {
        if (decision == RoutingDecision.BLOCK) {
            //假装连接成功
            DefaultSocks5CommandResponse commandResponse = new DefaultSocks5CommandResponse(Socks5CommandStatus.SUCCESS, Socks5AddressType.IPv4);
            ctx.writeAndFlush(commandResponse);
            ctx.pipeline().addLast("HttpServerCodec", new HttpServerCodec());
            ctx.pipeline().addLast(new BlackListInboundHandler("socks5", msg.dstAddr(), msg.dstPort()));
            ctx.pipeline().remove(Socks5CommandRequestInboundHandler.class);
            ctx.pipeline().remove(Socks5CommandRequestDecoder.class);
            //静态链的 relay 需随握手 handler 一并移除，否则黑名单拦截页的数据会被未激活的 relay 释放（Task 3 审查回归发现）
            ctx.pipeline().remove(RelayHandler.class);
            //补全监控计数目标：黑名单拒绝也在监控页展示（模式=BLOCK，字节统计仅拦截页回放）
            TrafficCounter counter = ctx.channel().attr(ConnectionTrafficHandler.COUNTER_KEY).get();
            if (counter != null) {
                counter.setTarget("socks5", RoutingDecision.BLOCK, msg.dstAddr(), msg.dstPort());
            }
            return;
        }
        log.debug("准备连接目标服务器，ip={},port={}", msg.dstAddr(), msg.dstPort());
        Bootstrap bootstrap = new Bootstrap();
        bootstrap = bootstrap.group(eventExecutors)
                .channel(NioSocketChannel.class)
                .option(ChannelOption.TCP_NODELAY, true)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MILLIS);
        if (decision == RoutingDecision.PROXY) {
            proxyConnect(ctx, msg, socks5AddressType, bootstrap, decision);
        } else {
            directConnect(ctx, msg, socks5AddressType, bootstrap, decision);
        }
    }

    /**
     * 连接成功后的统一处理：必须在客户端 eventLoop 上执行。
     * 移除握手 decoder 与自身、激活 relay、回 SUCCESS——全程单线程，无 pipeline 竞态
     */
    private void onConnectSuccess(ChannelHandlerContext ctx, Channel outboundChannel,
                                  Socks5AddressType socks5AddressType, RoutingDecision decision,
                                  String dstAddr, int dstPort) {
        if (!ctx.channel().isActive()) {
            //客户端已在出站连接建立期间断开：relay 未激活，其 channelInactive 已过（无级联），直接关闭出站连接防止孤儿化
            log.info("客户端连接已断开，关闭出站连接");
            outboundChannel.close();
            return;
        }
        ctx.pipeline().remove(Socks5CommandRequestDecoder.class);
        ctx.pipeline().remove(Socks5CommandRequestInboundHandler.class);
        relayHandler.activate(outboundChannel);
        //补全监控计数目标：成功建连后才标记，页面展示该连接的协议/模式/目标
        TrafficCounter counter = ctx.channel().attr(ConnectionTrafficHandler.COUNTER_KEY).get();
        if (counter != null) {
            counter.setTarget("socks5", decision, dstAddr, dstPort);
        }
        DefaultSocks5CommandResponse commandResponse = new DefaultSocks5CommandResponse(Socks5CommandStatus.SUCCESS, Socks5AddressType.IPv4);
        ctx.writeAndFlush(commandResponse);
    }

    private void onConnectFailure(ChannelHandlerContext ctx, Socks5AddressType socks5AddressType,
                                  String target, int port) {
        log.error("连接目标服务器失败,address={},port={}", target, port);
        DefaultSocks5CommandResponse commandResponse = new DefaultSocks5CommandResponse(Socks5CommandStatus.FAILURE, Socks5AddressType.IPv4);
        ctx.writeAndFlush(commandResponse);
    }

    private void directConnect(ChannelHandlerContext ctx, DefaultSocks5CommandRequest msg,
                               Socks5AddressType socks5AddressType, Bootstrap bootstrap, RoutingDecision decision) {
        log.info("[direct][socks5] {}:{}", msg.dstAddr(), msg.dstPort());
        bootstrap.handler(new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(SocketChannel ch) throws Exception {
                //出站侧固定装配：数据回写客户端，断开级联关闭——全部在出站 channel 的 eventLoop 上完成
                ch.pipeline().addLast(new RelayHandler(ctx.channel()));
            }
        });
        ChannelFuture future = bootstrap.connect(msg.dstAddr(), msg.dstPort());
        future.addListener((ChannelFuture f) -> {
            Channel clientChannel = ctx.channel();
            if (f.isSuccess()) {
                //所有对客户端 pipeline 的操作调度到客户端 eventLoop，与原 IO 事件串行
                clientChannel.eventLoop().execute(() ->
                        onConnectSuccess(ctx, f.channel(), socks5AddressType, decision, msg.dstAddr(), msg.dstPort()));
            } else {
                clientChannel.eventLoop().execute(() -> onConnectFailure(ctx, socks5AddressType, msg.dstAddr(), msg.dstPort()));
            }
        });
    }

    private void proxyConnect(ChannelHandlerContext ctx, DefaultSocks5CommandRequest msg,
                              Socks5AddressType socks5AddressType, Bootstrap bootstrap, RoutingDecision decision) {
        log.info("[proxy][socks5] {}:{}", msg.dstAddr(), msg.dstPort());
        bootstrap.handler(new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(SocketChannel ch) throws Exception {
                ch.pipeline().addLast(SslUtil.getContext().newHandler(ch.alloc()));
                ch.pipeline().addLast(new TrojanRequestEncoder(
                        configProperties.getTrojanPassword(),
                        socks5AddressType.byteValue(),
                        msg.dstAddr(),
                        msg.dstPort()));
                //出站侧固定装配：服务端数据回写客户端
                ch.pipeline().addLast(new RelayHandler(ctx.channel()));
            }
        });
        ChannelFuture future = bootstrap.connect(configProperties.getTrojanServerHost(), configProperties.getTrojanServerPort());
        future.addListener((ChannelFuture f) -> {
            Channel clientChannel = ctx.channel();
            if (f.isSuccess()) {
                clientChannel.eventLoop().execute(() ->
                        onConnectSuccess(ctx, f.channel(), socks5AddressType, decision, msg.dstAddr(), msg.dstPort()));
            } else {
                clientChannel.eventLoop().execute(() -> onConnectFailure(ctx, socks5AddressType,
                        configProperties.getTrojanServerHost(), configProperties.getTrojanServerPort()));
            }
        });
    }
}
