package com.kdyzm.trojan.client.netty.outbound;

import com.kdyzm.trojan.client.netty.proxy.ProxyNode;
import com.kdyzm.trojan.client.netty.singbox.CoreStatus;

import java.io.IOException;

/**
 * 当前激活节点切换抽象：由 OutboundManager 实现，NodeService/SubscriptionService 通过它触发
 * 原生 Trojan 或 sing-box 出站的事务式切换，避免直接依赖内核运行期实现。
 */
public interface ActiveNodeSwitcher {

    /**
     * 启动前准备：activeOrNull 为非原生节点时由实现方将当前出站置为不可用占位；
     * 为 null 或原生节点时不修改当前出站。
     */
    void prepareStartup(ProxyNode activeOrNull);

    /**
     * 切换为原生 Trojan 出站，并停止当前 sing-box 实例。
     */
    void activateNative() throws IOException;

    /**
     * 校验节点并在新 sing-box 实例就绪后切换出站；失败时保持原出站不变。
     */
    void activateNode(ProxyNode node) throws IOException;

    /**
     * 当前 sing-box 内核状态快照；默认无需内核（NOT_REQUIRED），OutboundManager 委托给运行期。
     */
    default CoreStatus coreStatus() {
        return new CoreStatus(CoreStatus.State.NOT_REQUIRED, null, null, null, null, null);
    }
}
