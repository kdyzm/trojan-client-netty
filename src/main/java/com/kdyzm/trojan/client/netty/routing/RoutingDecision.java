package com.kdyzm.trojan.client.netty.routing;

/**
 * 路由决策：走 trojan 代理 / 直连 / 拒绝
 */
public enum RoutingDecision {
    PROXY,
    DIRECT,
    BLOCK
}