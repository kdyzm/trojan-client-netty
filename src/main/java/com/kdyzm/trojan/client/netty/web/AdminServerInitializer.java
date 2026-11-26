package com.kdyzm.trojan.client.netty.web;

import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;

public class AdminServerInitializer extends ChannelInitializer<Channel> {

    private static final int MAX_CONTENT_LENGTH = 2 * 1024 * 1024;

    private final AdminHttpHandler handler;

    public AdminServerInitializer(AdminHttpHandler handler) {
        this.handler = handler;
    }

    @Override
    protected void initChannel(Channel ch) {
        ch.pipeline().addLast(new HttpServerCodec());
        ch.pipeline().addLast(new HttpObjectAggregator(MAX_CONTENT_LENGTH));
        ch.pipeline().addLast(handler);
    }
}
