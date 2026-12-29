package com.kdyzm.trojan.client.netty.inbound;

import com.kdyzm.trojan.client.netty.outbound.OutboundManager;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.routing.RuleEngine;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.socksx.v5.DefaultSocks5CommandRequest;
import io.netty.handler.codec.socksx.v5.DefaultSocks5CommandResponse;
import io.netty.handler.codec.socksx.v5.Socks5AddressType;
import io.netty.handler.codec.socksx.v5.Socks5CommandRequestDecoder;
import io.netty.handler.codec.socksx.v5.Socks5CommandStatus;
import io.netty.handler.codec.socksx.v5.Socks5CommandType;
import io.netty.handler.codec.socksx.v5.Socks5ServerEncoder;
import io.netty.util.CharsetUtil;
import io.netty.util.ReferenceCountUtil;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 不支持的 SOCKS5 命令（UDP ASSOCIATE / BIND）应返回 COMMAND_UNSUPPORTED 并关闭连接
 */
public class Socks5CommandRequestInboundHandlerTest {

    private RuleEngine engine(String mode, String... lines) {
        java.util.List<com.kdyzm.trojan.client.netty.routing.RoutingRule> rules =
                lines.length == 0
                        ? java.util.Collections.<com.kdyzm.trojan.client.netty.routing.RoutingRule>emptyList()
                        : com.kdyzm.trojan.client.netty.routing.RuleParser.parseAll(
                                String.join(System.lineSeparator(), lines));
        com.kdyzm.trojan.client.netty.routing.RoutingSettings settings =
                com.kdyzm.trojan.client.netty.routing.RoutingSettings.parse(
                        mode, "direct", "as-is",
                        com.kdyzm.trojan.client.netty.routing.RoutingSettings.defaults());
        com.kdyzm.trojan.client.netty.routing.RoutingTable table =
                new com.kdyzm.trojan.client.netty.routing.RoutingTable(
                        com.kdyzm.trojan.client.netty.routing.RuleCompiler.compile(rules),
                        settings, com.kdyzm.trojan.client.netty.geo.GeoData.empty());
        return new RuleEngine(() -> table, null);
    }

    private Socks5CommandRequestInboundHandler newHandler() {
        ConfigProperties configProperties = new ConfigProperties();
        configProperties.setProxyMode("global");
        return new Socks5CommandRequestInboundHandler(null,
                engine("global"), new OutboundManager(configProperties), new RelayHandler());
    }

    @Test
    public void testUdpAssociateRejected() {
        EmbeddedChannel channel = new EmbeddedChannel(newHandler());
        DefaultSocks5CommandRequest request = new DefaultSocks5CommandRequest(
                Socks5CommandType.UDP_ASSOCIATE, Socks5AddressType.DOMAIN, "example.com", 53);
        channel.writeInbound(request);

        DefaultSocks5CommandResponse response = channel.readOutbound();
        assertEquals(Socks5CommandStatus.COMMAND_UNSUPPORTED, response.status());
        assertFalse("回复不支持后应关闭连接", channel.isOpen());
        channel.finishAndReleaseAll();
    }

    @Test
    public void testUdpAssociateRejectedWithIpv4BoundAddress() {
        EmbeddedChannel channel = new EmbeddedChannel(newHandler());
        DefaultSocks5CommandRequest request = new DefaultSocks5CommandRequest(
                Socks5CommandType.UDP_ASSOCIATE, Socks5AddressType.DOMAIN, "example.com", 53);
        channel.writeInbound(request);

        DefaultSocks5CommandResponse response = channel.readOutbound();
        assertEquals(Socks5CommandStatus.COMMAND_UNSUPPORTED, response.status());
        // domain 请求也不能把 ATYP=DOMAIN 回显成空域名：BND.ADDR 固定 IPv4 0.0.0.0:0
        assertEquals(Socks5AddressType.IPv4, response.bndAddrType());
        assertFalse(channel.isOpen());
        channel.finishAndReleaseAll();
    }

    @Test
    public void testBindRejected() {
        EmbeddedChannel channel = new EmbeddedChannel(newHandler());
        DefaultSocks5CommandRequest request = new DefaultSocks5CommandRequest(
                Socks5CommandType.BIND, Socks5AddressType.IPv4, "127.0.0.1", 8080);
        channel.writeInbound(request);

        DefaultSocks5CommandResponse response = channel.readOutbound();
        assertEquals(Socks5CommandStatus.COMMAND_UNSUPPORTED, response.status());
        assertFalse(channel.isOpen());
        channel.finishAndReleaseAll();
    }

    /**
     * Task 3 审查回归：BLOCK 分支需把静态链上的 relay 一并移除。
     * 否则浏览器收到假 SUCCESS 后发的 HTTP 请求先到未激活 relay 被释放，
     * 永远到不了 HttpServerCodec/BlackListInboundHandler，黑名单拦截页不响应。
     * 静态链装配（与 NettyServerInitializer 一致）：encoder + decoder + commandHandler + 同一 relay 实例。
     * 决策已改为异步（RuleEngine.decide + 客户端 eventLoop 回跳），因此写入后需 runPendingTasks。
     */
    @Test
    public void testBlockedDomainServesBlacklistPageAfterAsyncDecision() {
        RelayHandler relay = new RelayHandler();
        Socks5CommandRequestInboundHandler handler = new Socks5CommandRequestInboundHandler(
                null, engine("rule", "DOMAIN,blocked.com,BLOCK"),
                new OutboundManager(new ConfigProperties()), relay);
        EmbeddedChannel channel = new EmbeddedChannel(Socks5ServerEncoder.DEFAULT,
                new Socks5CommandRequestDecoder(), handler, relay);
        try {
            channel.writeInbound(new DefaultSocks5CommandRequest(
                    Socks5CommandType.CONNECT, Socks5AddressType.DOMAIN, "blocked.com", 80));
            channel.runPendingTasks();
            assertNull(channel.pipeline().get(RelayHandler.class));

            String crlf = String.valueOf((char) 13) + (char) 10;
            ByteBuf httpRequest = Unpooled.copiedBuffer(
                    "GET / HTTP/1.1" + crlf + "Host: blocked.com" + crlf + crlf, CharsetUtil.UTF_8);
            channel.writeInbound(httpRequest);
            channel.runPendingTasks();

            Object first = channel.readOutbound();
            assertTrue(first instanceof ByteBuf);
            ((ByteBuf) first).release();

            boolean httpOkFound = false;
            Object out;
            while ((out = channel.readOutbound()) != null) {
                if (out instanceof ByteBuf) {
                    String content = ((ByteBuf) out).toString(CharsetUtil.UTF_8);
                    if (content.startsWith("HTTP/1.1 200 OK")) {
                        httpOkFound = true;
                    }
                }
                ReferenceCountUtil.release(out);
            }
            assertTrue(httpOkFound);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

}
