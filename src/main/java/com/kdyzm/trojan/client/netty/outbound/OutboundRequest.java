package com.kdyzm.trojan.client.netty.outbound;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.EventLoopGroup;
import lombok.Getter;

/**
 * 一次出站连接所需的上下文参数。
 * preRelayHandler 可为 null；非空时会加入出站 pipeline 中 RelayHandler 之前
 * （例如 HTTP 明文转发的 UpgradeResponseWatcher）。
 */
@Getter
public final class OutboundRequest {

    private final String targetHost;

    private final int targetPort;

    private final EventLoopGroup eventLoopGroup;

    private final Channel clientChannel;

    private final ChannelHandler preRelayHandler;

    public OutboundRequest(String targetHost, int targetPort, EventLoopGroup eventLoopGroup,
                           Channel clientChannel, ChannelHandler preRelayHandler) {
        this.targetHost = targetHost;
        this.targetPort = targetPort;
        this.eventLoopGroup = eventLoopGroup;
        this.clientChannel = clientChannel;
        this.preRelayHandler = preRelayHandler;
    }
}
