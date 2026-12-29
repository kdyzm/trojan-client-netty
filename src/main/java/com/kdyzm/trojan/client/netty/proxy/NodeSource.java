package com.kdyzm.trojan.client.netty.proxy;

/**
 * 节点来源。
 */
public enum NodeSource {

    /**
     * 来自 config.yml 的原生 Trojan 节点（固定 id 为 native-trojan，不可编辑/删除）
     */
    NATIVE,

    /**
     * 手动添加的节点
     */
    MANUAL,

    /**
     * 通过订阅导入的节点
     */
    SUBSCRIPTION
}
