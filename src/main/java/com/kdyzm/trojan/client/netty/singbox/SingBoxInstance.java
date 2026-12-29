package com.kdyzm.trojan.client.netty.singbox;

import com.kdyzm.trojan.client.netty.proxy.ProxyNode;

/**
 * 已启动的 sing-box 内核实例（本地 SOCKS 端口、进程 pid 与对应节点）。
 */
public final class SingBoxInstance {

    private final int port;
    private final long pid;
    private final ProxyNode node;

    public SingBoxInstance(int port, long pid, ProxyNode node) {
        this.port = port;
        this.pid = pid;
        this.node = node;
    }

    /** 本地 SOCKS5 入站端口 */
    public int port() {
        return port;
    }

    /** 内核进程 pid；无法获取时为 -1 */
    public long pid() {
        return pid;
    }

    /** 该实例对应的代理节点 */
    public ProxyNode node() {
        return node;
    }
}
