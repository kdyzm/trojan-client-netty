package com.kdyzm.trojan.client.netty.inbound;

import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.CharsetUtil;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BlackListInboundHandlerTest {

    @Test
    public void testServesBundledBlacklistPage() {
        EmbeddedChannel channel = new EmbeddedChannel(new BlackListInboundHandler());
        channel.writeInbound(new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/blocked"));

        HttpResponse response = channel.readOutbound();
        assertEquals(HttpResponseStatus.OK, response.status());
        assertEquals("text/html; charset=UTF-8",
                response.headers().get(HttpHeaderNames.CONTENT_TYPE));

        ByteBuf body = channel.readOutbound();
        String html = body.toString(CharsetUtil.UTF_8);
        assertTrue("应读取 classpath 中的 blacklist.html", html.contains("URL过滤"));
        body.release();

        channel.finishAndReleaseAll();
    }

    @Test
    public void testFaviconClosesConnection() {
        EmbeddedChannel channel = new EmbeddedChannel(new BlackListInboundHandler());
        channel.writeInbound(new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/favicon.ico"));
        assertFalse(channel.isOpen());
        channel.finishAndReleaseAll();
    }
}
