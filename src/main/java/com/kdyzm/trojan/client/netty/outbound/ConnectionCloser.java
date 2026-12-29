package com.kdyzm.trojan.client.netty.outbound;

/**
 * 关闭全部本地代理客户端连接的钩子；切换节点成功后调用，让客户端重连到新出站。
 */
@FunctionalInterface
public interface ConnectionCloser {

    /**
     * 关闭当前所有经过本地代理端口的客户端连接（含 SOCKS5/HTTP、PROXY/DIRECT）。
     *
     * @return 实际触发关闭的连接数量
     */
    int closeAllConnections();
}
