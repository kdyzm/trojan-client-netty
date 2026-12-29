package com.kdyzm.trojan.client.netty.outbound;

/**
 * 出站策略路由：按路由决策选择直连或代理出站。
 */
public interface OutboundRouter {

    Outbound direct();

    Outbound proxy();
}
