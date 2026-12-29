package com.kdyzm.trojan.client.netty.web;

import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;

public class AdminServerInitializerTest {

    @Test
    public void testPipelineContainsCodecAggregatorAndHandler() {
        AdminHttpHandler handler = new AdminHttpHandler(null, null, Runnable::run,
                null, null, null, null, null);
        EmbeddedChannel channel = new EmbeddedChannel(new AdminServerInitializer(handler));
        assertNotNull(channel.pipeline().get(HttpServerCodec.class));
        assertNotNull(channel.pipeline().get(HttpObjectAggregator.class));
        assertNotNull(channel.pipeline().get(AdminHttpHandler.class));
        channel.finishAndReleaseAll();
    }
}
