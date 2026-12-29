package com.kdyzm.trojan.client.netty.outbound;

import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.proxy.NativeNode;
import com.kdyzm.trojan.client.netty.proxy.NodeSource;
import com.kdyzm.trojan.client.netty.proxy.NodeStore;
import com.kdyzm.trojan.client.netty.proxy.ProtocolValidator;
import com.kdyzm.trojan.client.netty.proxy.ProxyNode;
import com.kdyzm.trojan.client.netty.singbox.CoreStatus;
import com.kdyzm.trojan.client.netty.singbox.SingBoxInstance;
import com.kdyzm.trojan.client.netty.singbox.SingBoxRuntime;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.util.function.BiFunction;

/**
 * 出站路由器兼激活节点切换器：DIRECT 固定使用直连单例；PROXY 初始为 config.yml 配置的原生
 * Trojan 出站，切换到 sing-box 节点时采用事务式切换：先启动新内核实例并等待就绪，
 * 再原子替换当前出站并激活新实例（停止旧实例）；任一步失败保持原出站不变。
 */
@Slf4j
public final class OutboundManager implements OutboundRouter, ActiveNodeSwitcher {

    private static final DirectOutbound DIRECT_OUTBOUND = new DirectOutbound();

    private static final String UNAVAILABLE_STARTUP_REASON = "sing-box 节点正在启动";

    private static final BiFunction<ProxyNode, SingBoxInstance, Outbound> DEFAULT_SINGBOX_FACTORY =
            (node, instance) -> new SingBoxOutbound(node.getId(), node.getName(), instance.port());

    private final ConfigProperties properties;

    /** 节点存储：保留供后续状态查询/扩展使用（切换流程不直接读写 store） */
    private final NodeStore nodeStore;

    private final SingBoxRuntime singBoxRuntime;

    private final BiFunction<ProxyNode, SingBoxInstance, Outbound> singboxOutboundFactory;

    private final ConnectionCloser connectionCloser;

    private volatile Outbound currentProxy;

    /** 当前激活的 sing-box 实例；切回原生或启动占位时清空 */
    private volatile SingBoxInstance currentInstance;

    /** 当前节点 id；原生或启动占位时同步更新 */
    private volatile String currentNodeId;

    /**
     * 兼容历史单测/原生模式：无 sing-box 运行期，PROXY 固定使用原生 Trojan。
     */
    public OutboundManager(ConfigProperties properties) {
        this(properties, null, null, null, null);
    }

    public OutboundManager(ConfigProperties properties, NodeStore nodeStore, SingBoxRuntime singBoxRuntime) {
        this(properties, nodeStore, singBoxRuntime, null, null);
    }

    /**
     * @param properties            配置（原生 Trojan 出站与节点视图来源）
     * @param nodeStore             节点存储（保留供状态查询/扩展使用）
     * @param singBoxRuntime        sing-box 运行期，可为 null（仅原生模式）
     * @param singboxOutboundFactory sing-box 出站工厂，入参为节点与已启动实例；为空时默认创建 SingBoxOutbound
     */
    public OutboundManager(ConfigProperties properties, NodeStore nodeStore, SingBoxRuntime singBoxRuntime,
                           BiFunction<ProxyNode, SingBoxInstance, Outbound> singboxOutboundFactory) {
        this(properties, nodeStore, singBoxRuntime, singboxOutboundFactory, null);
    }

    public OutboundManager(ConfigProperties properties, NodeStore nodeStore, SingBoxRuntime singBoxRuntime,
                           BiFunction<ProxyNode, SingBoxInstance, Outbound> singboxOutboundFactory,
                           ConnectionCloser connectionCloser) {
        this.properties = properties;
        this.nodeStore = nodeStore;
        this.singBoxRuntime = singBoxRuntime;
        this.singboxOutboundFactory = singboxOutboundFactory == null
                ? DEFAULT_SINGBOX_FACTORY : singboxOutboundFactory;
        this.connectionCloser = connectionCloser;
        this.currentProxy = new NativeTrojanOutbound(properties);
        this.currentNodeId = NativeNode.NATIVE_ID;
    }

    @Override
    public Outbound direct() {
        return DIRECT_OUTBOUND;
    }

    @Override
    public Outbound proxy() {
        return currentProxy;
    }

    @Override
    public synchronized void prepareStartup(ProxyNode activeOrNull) {
        if (activeOrNull == null || isNativeNode(activeOrNull)) {
            return;
        }
        currentProxy = new UnavailableOutbound(UNAVAILABLE_STARTUP_REASON);
        currentInstance = null;
        currentNodeId = activeOrNull.getId();
        log.info("准备启动 sing-box 节点: id={}, name={}（启动完成前出站暂不可用）",
                activeOrNull.getId(), activeOrNull.getName());
    }

    @Override
    public synchronized void activateNative() throws IOException {
        currentProxy = new NativeTrojanOutbound(properties);
        currentInstance = null;
        currentNodeId = NativeNode.NATIVE_ID;
        if (singBoxRuntime != null) {
            try {
                singBoxRuntime.stopCurrent();
            } catch (RuntimeException e) {
                //原生出站已生效；停止内核失败只告警，不阻断切回原生
                log.warn("停止 sing-box 内核失败（当前出站已切回原生 Trojan）: {}", e.getMessage());
            }
        }
        log.info("当前出站已切换为原生 Trojan: {}", currentProxy.label());
        closeActiveConnections("当前出站已切换回原生 Trojan");
    }

    @Override
    public synchronized void activateNode(ProxyNode node) throws IOException {
        ProtocolValidator.validate(node);
        if (singBoxRuntime == null) {
            throw new IOException("sing-box 内核运行期未配置，无法切换到节点: " + node.getId());
        }
        final SingBoxInstance instance;
        try {
            instance = singBoxRuntime.launch(node);
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IOException("启动 sing-box 内核失败: " + e.getMessage(), e);
        }
        if (instance == null) {
            throw new IOException("启动 sing-box 内核失败: 未返回实例");
        }

        final Outbound candidate;
        try {
            candidate = singboxOutboundFactory.apply(node, instance);
        } catch (RuntimeException e) {
            discardQuietly(instance);
            throw new IOException("创建 sing-box 出站失败: " + e.getMessage(), e);
        }
        if (candidate == null) {
            discardQuietly(instance);
            throw new IOException("创建 sing-box 出站失败: 工厂返回空值");
        }

        final Outbound previousProxy = currentProxy;
        final SingBoxInstance previousInstance = currentInstance;
        final String previousNodeId = currentNodeId;
        //先切换出站引用再激活新实例（activate 会停止旧实例）；失败则回滚并丢弃新实例，保持原出站
        currentProxy = candidate;
        currentInstance = instance;
        currentNodeId = node.getId();
        try {
            singBoxRuntime.activate(instance);
        } catch (RuntimeException e) {
            currentProxy = previousProxy;
            currentInstance = previousInstance;
            currentNodeId = previousNodeId;
            discardQuietly(instance);
            throw new IOException("激活 sing-box 内核失败: " + e.getMessage(), e);
        }
        log.info("当前出站已切换为 sing-box 节点: id={}, name={}, port={}",
                node.getId(), node.getName(), instance.port());
        closeActiveConnections("当前出站已切换为节点 " + node.getName());
    }

    @Override
    public CoreStatus coreStatus() {
        if (singBoxRuntime == null) {
            return new CoreStatus(CoreStatus.State.NOT_REQUIRED, null, null, null, null, null);
        }
        CoreStatus status = singBoxRuntime.status();
        if (status == null) {
            return new CoreStatus(CoreStatus.State.NOT_REQUIRED, null, null, null, null, null);
        }
        return status;
    }

    private void closeActiveConnections(String reason) {
        if (connectionCloser == null) {
            return;
        }
        try {
            int closed = connectionCloser.closeAllConnections();
            if (closed > 0) {
                log.info("{}，已断开 {} 条本地代理连接以便客户端重连", reason, closed);
            }
        } catch (RuntimeException e) {
            //断开旧连接失败不影响节点切换结果，新连接仍会使用新出站
            log.warn("断开本地代理连接失败: {}", e.getMessage());
        }
    }

    private void discardQuietly(SingBoxInstance instance) {
        if (singBoxRuntime == null || instance == null) {
            return;
        }
        try {
            singBoxRuntime.discard(instance);
        } catch (RuntimeException e) {
            log.warn("清理未激活的 sing-box 实例失败: {}", e.getMessage());
        }
    }

    private static boolean isNativeNode(ProxyNode node) {
        return NativeNode.NATIVE_ID.equals(node.getId()) || node.getSource() == NodeSource.NATIVE;
    }
}
