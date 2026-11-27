package com.kdyzm.trojan.client.netty.inbound;

import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.CharsetUtil;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BlackListInboundHandlerTest {

    @Test
    public void testServesBundledBlacklistPage() {
        EmbeddedChannel channel = new EmbeddedChannel(new BlackListInboundHandler());
        channel.writeInbound(new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/blocked"));

        FullHttpResponse response = channel.readOutbound();
        assertEquals(HttpResponseStatus.OK, response.status());
        assertEquals("text/html; charset=UTF-8",
                response.headers().get(HttpHeaderNames.CONTENT_TYPE));

        String html = response.content().toString(CharsetUtil.UTF_8);
        assertTrue("应读取 classpath 中的 blacklist.html", html.contains("URL过滤"));
        response.release();

        channel.finishAndReleaseAll();
    }

    @Test
    public void testHeadRequestHasNoBody() {
        EmbeddedChannel channel = new EmbeddedChannel(new BlackListInboundHandler());
        channel.writeInbound(new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.HEAD, "/blocked"));

        FullHttpResponse response = channel.readOutbound();
        assertEquals(0, response.content().readableBytes());
        assertTrue(response.headers().getInt(HttpHeaderNames.CONTENT_LENGTH) > 0);
        response.release();
        channel.finishAndReleaseAll();
    }

    @Test
    public void testFaviconClosesConnection() {
        EmbeddedChannel channel = new EmbeddedChannel(new BlackListInboundHandler());
        channel.writeInbound(new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/favicon.ico"));
        assertFalse(channel.isOpen());
        channel.finishAndReleaseAll();
    }

    @Test
    public void testBlockLogUsesUnifiedFormat() {
        Logger logger = (Logger) LoggerFactory.getLogger(BlackListInboundHandler.class);
        Level previousLevel = logger.getLevel();
        logger.setLevel(Level.INFO);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        EmbeddedChannel channel = new EmbeddedChannel(
                new BlackListInboundHandler("connect", "blocked.com", 443));
        try {
            channel.writeInbound(new DefaultHttpRequest(HttpVersion.HTTP_1_1,
                    HttpMethod.CONNECT, "blocked.com:443"));
            assertTrue(appender.list.stream().anyMatch(event ->
                    "[block][connect] blocked.com:443".equals(event.getFormattedMessage())));
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previousLevel);
            channel.finishAndReleaseAll();
        }
    }
}
