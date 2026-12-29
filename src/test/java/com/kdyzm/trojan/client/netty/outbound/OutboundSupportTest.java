package com.kdyzm.trojan.client.netty.outbound;

import com.kdyzm.trojan.client.netty.inbound.RelayHandler;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOption;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * 出站公共装配与默认路由的单元测试：
 * addTail 的 pipeline 顺序（preRelayHandler → RelayHandler）以及默认出站策略类型与 label 安全性。
 */
public class OutboundSupportTest {

    @Test
    public void testAddTailOrdersPreRelayHandlerBeforeRelayHandler() {
        EmbeddedChannel client = new EmbeddedChannel();
        EmbeddedChannel outbound = new EmbeddedChannel();
        try {
            ChannelInboundHandlerAdapter preRelay = new ChannelInboundHandlerAdapter();
            OutboundRequest request = new OutboundRequest("example.com", 80, client.eventLoop(), client, preRelay);

            OutboundSupport.addTail(outbound.pipeline(), request);

            List<ChannelHandler> handlers = new ArrayList<ChannelHandler>(outbound.pipeline().toMap().values());
            assertEquals(2, handlers.size());
            assertSame(preRelay, handlers.get(0));
            assertTrue(handlers.get(1) instanceof RelayHandler);

            // RelayHandler 必须引用传入的 clientChannel：出站收到的数据应回写到客户端 channel
            ByteBuf data = Unpooled.wrappedBuffer(new byte[]{1, 2, 3});
            outbound.writeInbound(data);
            Object forwarded = client.readOutbound();
            assertSame(data, forwarded);
            ((ByteBuf) forwarded).release();
            assertNull(outbound.readOutbound());
        } finally {
            client.finishAndReleaseAll();
            outbound.finishAndReleaseAll();
        }
    }

    @Test
    public void testAddTailWithoutPreRelayHandlerOnlyAddsRelayHandler() {
        EmbeddedChannel client = new EmbeddedChannel();
        EmbeddedChannel outbound = new EmbeddedChannel();
        try {
            OutboundRequest request = new OutboundRequest("example.com", 443, client.eventLoop(), client, null);

            OutboundSupport.addTail(outbound.pipeline(), request);

            assertEquals(1, outbound.pipeline().toMap().size());
            assertNotNull(outbound.pipeline().get(RelayHandler.class));

            ByteBuf data = Unpooled.wrappedBuffer(new byte[]{9});
            outbound.writeInbound(data);
            Object forwarded = client.readOutbound();
            assertSame(data, forwarded);
            ((ByteBuf) forwarded).release();
        } finally {
            client.finishAndReleaseAll();
            outbound.finishAndReleaseAll();
        }
    }

    @Test
    public void testBootstrapUsesRequestEventLoopAndSocketOptions() {
        EmbeddedChannel client = new EmbeddedChannel();
        try {
            OutboundRequest request = new OutboundRequest("example.com", 80, client.eventLoop(), client, null);
            Bootstrap bootstrap = OutboundSupport.bootstrap(request);

            assertSame(client.eventLoop(), bootstrap.config().group());
            assertNotNull("应配置 NioSocketChannel 工厂", bootstrap.config().channelFactory());
            assertEquals(Boolean.TRUE, bootstrap.config().options().get(ChannelOption.TCP_NODELAY));
            assertEquals(Integer.valueOf(2000),
                    bootstrap.config().options().get(ChannelOption.CONNECT_TIMEOUT_MILLIS));
        } finally {
            client.finishAndReleaseAll();
        }
    }

    @Test
    public void testOutboundManagerDefaultsToNativeTrojanAndDirect() {
        ConfigProperties config = new ConfigProperties();
        config.setTrojanServerHost("trojan.example.com");
        config.setTrojanServerPort(443);
        config.setTrojanPassword("s3cr3t-password");
        OutboundManager manager = new OutboundManager(config);

        Outbound proxy = manager.proxy();
        assertTrue(proxy instanceof NativeTrojanOutbound);
        assertNotNull(proxy.label());
        assertFalse(proxy.label().trim().isEmpty());
        assertFalse("label 不能泄露 Trojan 密码", proxy.label().contains("s3cr3t-password"));
        assertEquals("native-trojan trojan.example.com:443", proxy.label());

        Outbound direct = manager.direct();
        assertTrue(direct instanceof DirectOutbound);
        assertEquals("direct", direct.label());
        assertSame("direct() 应返回单例 DirectOutbound", direct, manager.direct());
    }
}
