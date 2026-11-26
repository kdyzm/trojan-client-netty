package com.kdyzm.trojan.client.netty.dns;

import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.handler.codec.dns.DatagramDnsQuery;
import io.netty.handler.codec.dns.DatagramDnsQueryDecoder;
import io.netty.handler.codec.dns.DatagramDnsResponse;
import io.netty.handler.codec.dns.DatagramDnsResponseEncoder;
import io.netty.handler.codec.dns.DefaultDnsRawRecord;
import io.netty.handler.codec.dns.DnsRecordType;
import io.netty.handler.codec.dns.DnsSection;
import org.junit.Test;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class NettyDnsResolverTest {

    private static final class DnsHandler extends SimpleChannelInboundHandler<DatagramDnsQuery> {
        @Override
        protected void channelRead0(ChannelHandlerContext ctx, DatagramDnsQuery query) {
            DatagramDnsResponse response = new DatagramDnsResponse(query.recipient(), query.sender(), query.id());
            response.addRecord(DnsSection.QUESTION, query.recordAt(DnsSection.QUESTION));
            response.addRecord(DnsSection.ANSWER, new DefaultDnsRawRecord("example.test.", DnsRecordType.A, 60,
                    Unpooled.wrappedBuffer(new byte[]{1, 2, 3, 4})));
            ctx.writeAndFlush(response);
        }
    }

    @Test
    public void testResolveWithCustomServer() throws Exception {
        EventLoopGroup serverGroup = new NioEventLoopGroup(1);
        Channel serverChannel = null;
        NettyDnsResolver resolver = null;
        try {
            Bootstrap bootstrap = new Bootstrap();
            bootstrap.group(serverGroup)
                    .channel(NioDatagramChannel.class)
                    .handler(new ChannelInitializer<DatagramChannel>() {
                        @Override
                        protected void initChannel(DatagramChannel ch) {
                            ch.pipeline().addLast(new DatagramDnsQueryDecoder());
                            ch.pipeline().addLast(new DatagramDnsResponseEncoder());
                            ch.pipeline().addLast(new DnsHandler());
                        }
                    });
            serverChannel = bootstrap.bind("127.0.0.1", 0).sync().channel();
            int port = ((InetSocketAddress) serverChannel.localAddress()).getPort();

            resolver = new NettyDnsResolver(
                    Collections.singletonList(new InetSocketAddress("127.0.0.1", port)),
                    2000, 60, false);
            List<InetAddress> addresses = resolver.resolve("example.test").get(3, TimeUnit.SECONDS);
            assertEquals(1, addresses.size());
            assertEquals("1.2.3.4", addresses.get(0).getHostAddress());
        } finally {
            if (resolver != null) {
                resolver.close();
            }
            if (serverChannel != null) {
                serverChannel.close().syncUninterruptibly();
            }
            serverGroup.shutdownGracefully().syncUninterruptibly();
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectsZeroTimeout() {
        new NettyDnsResolver(
                Collections.singletonList(new InetSocketAddress("127.0.0.1", 53)),
                0, 60, false);
    }

    @Test
    public void testResolveFailureCompletesExceptionally() throws Exception {
        int port;
        DatagramSocket probe = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        try {
            port = probe.getLocalPort();
        } finally {
            probe.close();
        }

        NettyDnsResolver resolver = new NettyDnsResolver(
                Collections.singletonList(new InetSocketAddress("127.0.0.1", port)),
                200, 60, false);
        try {
            CompletableFuture<List<InetAddress>> future = resolver.resolve("example.test");
            try {
                future.get(3, TimeUnit.SECONDS);
                fail("expected exceptional completion");
            } catch (ExecutionException expected) {
                // 无响应的 DNS 服务器必须让 future 异常完成，RuleEngine 才能回退到默认决策
            }
        } finally {
            resolver.close();
        }
    }
}
