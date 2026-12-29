package com.kdyzm.trojan.client.netty.outbound;

import io.netty.channel.ChannelFuture;

/**
 * 出站连接策略：负责完成到目标服务器的全部协议准备（TCP/TLS/协议握手），
 * future 成功即可进入双向透传。
 */
public interface Outbound {

    /**
     * 发起出站连接。
     *
     * @param request 本次连接的目标、线程组、客户端 channel 与尾部 handler 上下文
     * @return 连接结果 future
     */
    ChannelFuture connect(OutboundRequest request);

    /**
     * 用于日志与监控展示的出站标识，不得包含密码、UUID 等敏感信息。
     */
    String label();
}
