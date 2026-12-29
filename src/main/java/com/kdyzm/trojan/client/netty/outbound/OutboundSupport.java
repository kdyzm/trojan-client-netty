package com.kdyzm.trojan.client.netty.outbound;

import com.kdyzm.trojan.client.netty.inbound.RelayHandler;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;

/**
 * 出站连接公共装配：Bootstrap 基础参数与 pipeline 尾部（preRelayHandler → RelayHandler）。
 */
public final class OutboundSupport {

    /**
     * 出站连接超时时间，与历史实现保持一致
     */
    private static final int CONNECT_TIMEOUT_MILLIS = 2000;

    private OutboundSupport() {
    }

    /**
     * 创建已配置线程组、NioSocketChannel、TCP_NODELAY 与连接超时的 Bootstrap。
     */
    public static Bootstrap bootstrap(OutboundRequest request) {
        return new Bootstrap()
                .group(request.getEventLoopGroup())
                .channel(NioSocketChannel.class)
                .option(ChannelOption.TCP_NODELAY, true)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MILLIS);
    }

    /**
     * 创建 Bootstrap 并挂上 initializer。
     */
    public static Bootstrap bootstrap(OutboundRequest request,
                                      ChannelInitializer<SocketChannel> initializer) {
        return bootstrap(request).handler(initializer);
    }

    /**
     * 按固定顺序装配出站尾部：可选的 preRelayHandler 在前，RelayHandler 在最后。
     * RelayHandler 持有客户端 channel，数据回写客户端并在断开时级联关闭。
     */
    public static void addTail(ChannelPipeline pipeline, OutboundRequest request) {
        if (request.getPreRelayHandler() != null) {
            pipeline.addLast(request.getPreRelayHandler());
        }
        pipeline.addLast(new RelayHandler(request.getClientChannel()));
    }
}
