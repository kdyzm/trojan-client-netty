package com.kdyzm.trojan.client.netty.inbound.http;

import com.kdyzm.trojan.client.netty.geo.GeoData;
import com.kdyzm.trojan.client.netty.inbound.RelayHandler;
import com.kdyzm.trojan.client.netty.models.HostPort;
import com.kdyzm.trojan.client.netty.outbound.OutboundManager;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.routing.RoutingTable;
import com.kdyzm.trojan.client.netty.routing.RuleCompiler;
import com.kdyzm.trojan.client.netty.routing.RuleEngine;
import com.kdyzm.trojan.client.netty.routing.RuleParser;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

/**
 * HTTP 代理失败应答工具测试 + 异步决策接入测试
 */
public class HttpProxyInboundHandlerTest {

    @Test
    public void testBadGatewayResponse() {
        FullHttpResponse response = HttpProxyInboundHandler.badGatewayResponse(HttpVersion.HTTP_1_1);
        assertEquals(HttpResponseStatus.BAD_GATEWAY, response.status());
        assertEquals("0", response.headers().get(HttpHeaderNames.CONTENT_LENGTH));
        response.release();
    }

    @Test
    public void testBadGatewayResponseHttp10() {
        FullHttpResponse response = HttpProxyInboundHandler.badGatewayResponse(HttpVersion.HTTP_1_0);
        assertEquals(HttpVersion.HTTP_1_0, response.protocolVersion());
        response.release();
    }

    @Test
    public void testParseHostHeader() {
        HostPort hostPort = HttpProxyInboundHandler.parseHostHeader("Example.COM:8080");
        assertEquals("Example.COM", hostPort.getHost());
        assertEquals(8080, hostPort.getPort());

        HostPort noPort = HttpProxyInboundHandler.parseHostHeader("example.com");
        assertEquals("example.com", noPort.getHost());
        assertEquals(-1, noPort.getPort());

        HostPort ipv6 = HttpProxyInboundHandler.parseHostHeader("[::1]:443");
        assertEquals("::1", ipv6.getHost());
        assertEquals(443, ipv6.getPort());

        HostPort invalid = HttpProxyInboundHandler.parseHostHeader("example.com:abc");
        assertEquals(-1, invalid.getPort());
    }

    @Test
    public void testDecodeFailureIsRejectedWith400() {
        RuleEngine engine = new RuleEngine(() -> new RoutingTable(
                RuleCompiler.compile(RuleParser.parseAll("DOMAIN,nomatch.com,DIRECT")),
                RoutingSettings.parse("rule", "direct", "as-is", RoutingSettings.defaults()),
                GeoData.empty()), null);
        RelayHandler relay = new RelayHandler();
        HttpProxyInboundHandler handler = new HttpProxyInboundHandler(
                engine, new OutboundManager(new ConfigProperties()), null, relay);
        EmbeddedChannel channel = new EmbeddedChannel(handler, relay);
        try {
            DefaultFullHttpRequest request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1,
                    HttpMethod.POST, "http://example.com/");
            request.setDecoderResult(io.netty.handler.codec.DecoderResult.failure(
                    new IllegalArgumentException("bad framing")));
            channel.writeInbound(request);

            FullHttpResponse response = channel.readOutbound();
            assertEquals(HttpResponseStatus.BAD_REQUEST, response.status());
            response.release();
            assertFalse(channel.isOpen());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    public void testMissingTargetReturnsBadRequest() {
        RoutingSettings settings = RoutingSettings.parse("rule", "direct", "as-is",
                RoutingSettings.defaults());
        RoutingTable table = new RoutingTable(
                RuleCompiler.compile(RuleParser.parseAll("DOMAIN,nomatch.com,DIRECT")),
                settings, GeoData.empty());
        RuleEngine engine = new RuleEngine(() -> table, null);
        RelayHandler relay = new RelayHandler();
        HttpProxyInboundHandler handler = new HttpProxyInboundHandler(
                engine, new OutboundManager(new ConfigProperties()), null, relay);
        EmbeddedChannel channel = new EmbeddedChannel(handler, relay);
        try {
            channel.writeInbound(new DefaultFullHttpRequest(HttpVersion.HTTP_1_1,
                    HttpMethod.GET, "/no-host"));

            FullHttpResponse response = channel.readOutbound();
            assertEquals(HttpResponseStatus.BAD_REQUEST, response.status());
            assertEquals("0", response.headers().get(HttpHeaderNames.CONTENT_LENGTH));
            response.release();
            assertFalse("无法解析目标时应关闭连接", channel.isOpen());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    public void testAbsoluteFormWithoutHostStillRoutesByUri() {
        RoutingSettings settings = RoutingSettings.parse("rule", "direct", "as-is",
                RoutingSettings.defaults());
        RoutingTable table = new RoutingTable(
                RuleCompiler.compile(RuleParser.parseAll("DOMAIN,blocked.com,BLOCK")),
                settings, GeoData.empty());
        RuleEngine engine = new RuleEngine(() -> table, null);
        RelayHandler relay = new RelayHandler();
        HttpProxyInboundHandler handler = new HttpProxyInboundHandler(
                engine, new OutboundManager(new ConfigProperties()), null, relay);
        EmbeddedChannel channel = new EmbeddedChannel(handler, relay);
        try {
            //没有 Host 头，只能从 absolute-form 请求行取目标
            channel.writeInbound(new DefaultFullHttpRequest(HttpVersion.HTTP_1_1,
                    HttpMethod.GET, "http://blocked.com/"));
            channel.runPendingTasks();

            assertNull(channel.pipeline().get(RelayHandler.class));
            org.junit.Assert.assertNotNull(channel.pipeline().get(
                    com.kdyzm.trojan.client.netty.inbound.BlackListInboundHandler.class));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    public void testBlockDecisionSwapsPipelineAfterAsyncCallback() {
        RoutingSettings settings = RoutingSettings.parse("rule", "direct", "as-is",
                RoutingSettings.defaults());
        RoutingTable table = new RoutingTable(
                RuleCompiler.compile(RuleParser.parseAll("DOMAIN,blocked.com,BLOCK")),
                settings, GeoData.empty());
        RuleEngine engine = new RuleEngine(() -> table, null);
        RelayHandler relay = new RelayHandler();
        HttpProxyInboundHandler handler = new HttpProxyInboundHandler(
                engine, new OutboundManager(new ConfigProperties()), null, relay);
        EmbeddedChannel channel = new EmbeddedChannel(handler, relay);
        try {
            DefaultFullHttpRequest request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1,
                    HttpMethod.GET, "http://blocked.com/");
            request.headers().set("Host", "blocked.com");
            channel.writeInbound(request);
            channel.runPendingTasks();
            assertNull(channel.pipeline().get(RelayHandler.class));
            org.junit.Assert.assertNotNull(channel.pipeline().get(
                    com.kdyzm.trojan.client.netty.inbound.BlackListInboundHandler.class));
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
