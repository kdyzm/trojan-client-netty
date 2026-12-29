package com.kdyzm.trojan.client.netty.outbound;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.socket.SocketChannel;

/**
 * 直连出站：直接连接目标 host:port，出站 pipeline 只装配尾部转发。
 */
public class DirectOutbound implements Outbound {

    @Override
    public ChannelFuture connect(OutboundRequest request) {
        Bootstrap bootstrap = OutboundSupport.bootstrap(request, new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(SocketChannel ch) {
                OutboundSupport.addTail(ch.pipeline(), request);
            }
        });
        return bootstrap.connect(request.getTargetHost(), request.getTargetPort());
    }

    @Override
    public String label() {
        return "direct";
    }
}
