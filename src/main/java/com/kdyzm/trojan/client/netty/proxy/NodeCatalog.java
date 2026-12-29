package com.kdyzm.trojan.client.netty.proxy;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 节点目录内存快照：节点、订阅与当前激活节点 id。
 * 由 NodeStore 返回时列表已包装为不可变视图，原生节点不落盘、按需虚拟合成。
 */
@Getter
@AllArgsConstructor
public final class NodeCatalog {

    /**
     * 已持久化的自定义节点（不含原生节点）
     */
    private final List<ProxyNode> nodes;

    /**
     * 已保存的订阅元信息
     */
    private final List<Subscription> subscriptions;

    /**
     * 当前激活节点 id；未配置时固定为 native-trojan
     */
    private final String activeNodeId;
}
