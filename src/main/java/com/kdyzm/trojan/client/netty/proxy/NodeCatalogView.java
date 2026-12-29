package com.kdyzm.trojan.client.netty.proxy;

import com.kdyzm.trojan.client.netty.singbox.CoreStatus;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 节点管理视图：原生虚拟节点 + 持久化节点目录快照 + sing-box 内核状态。
 */
@Getter
@AllArgsConstructor
public final class NodeCatalogView {

    /**
     * 原生 Trojan 虚拟节点（来自 config.yml，不落盘）
     */
    private final ProxyNode nativeNode;

    /**
     * 持久化节点目录快照（nodes/subscriptions/activeNodeId）
     */
    private final NodeCatalog catalog;

    /**
     * sing-box 内核状态快照
     */
    private final CoreStatus core;
}
