package com.kdyzm.trojan.client.netty.outbound;

import io.netty.channel.ChannelFuture;

/**
 * 不可用出站占位：sing-box 节点启动完成前使用，连接立即以原因失败。
 */
public class UnavailableOutbound implements Outbound {

    private final String reason;

    public UnavailableOutbound(String reason) {
        this.reason = reason;
    }

    @Override
    public ChannelFuture connect(OutboundRequest request) {
        return request.getClientChannel().newFailedFuture(new IllegalStateException(reason));
    }

    @Override
    public String label() {
        return "unavailable";
    }
}
