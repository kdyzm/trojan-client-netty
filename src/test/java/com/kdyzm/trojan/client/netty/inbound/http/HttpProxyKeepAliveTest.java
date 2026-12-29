package com.kdyzm.trojan.client.netty.inbound.http;

import com.kdyzm.trojan.client.netty.geo.GeoData;
import com.kdyzm.trojan.client.netty.inbound.RelayHandler;
import com.kdyzm.trojan.client.netty.outbound.OutboundManager;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.routing.RuleCompiler;
import com.kdyzm.trojan.client.netty.routing.RuleEngine;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.routing.RoutingTable;
import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.CharsetUtil;
import io.netty.util.ReferenceCountUtil;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 明文 HTTP keep-alive：同一代理连接上的每个请求都必须改写为 origin-form 并转发，
 * 且后续请求不能把 Proxy-* 逐跳头带给源站。
 */
public class HttpProxyKeepAliveTest {

    /** 极简 origin：接受一个连接，按 \r\n\r\n 切分请求头并逐个回 200。 */
    private static final class Origin implements AutoCloseable {
        private final ServerSocket server;
        private final Thread thread;
        private final List<String> requests = Collections.synchronizedList(new ArrayList<String>());
        private volatile IOException failure;

        private Origin() throws IOException {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            thread = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(10000);
                    InputStream in = socket.getInputStream();
                    OutputStream out = socket.getOutputStream();
                    StringBuilder buffer = new StringBuilder();
                    byte[] bytes = new byte[4096];
                    int read;
                    while ((read = in.read(bytes)) != -1) {
                        buffer.append(new String(bytes, 0, read, StandardCharsets.UTF_8));
                        int end;
                        while ((end = buffer.indexOf("\r\n\r\n")) >= 0) {
                            requests.add(buffer.substring(0, end));
                            buffer.delete(0, end + 4);
                            out.write(("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n"
                                    + "Connection: keep-alive\r\n\r\nok").getBytes(StandardCharsets.UTF_8));
                            out.flush();
                        }
                    }
                } catch (IOException e) {
                    failure = e;
                }
            }, "origin-test-server");
            thread.setDaemon(true);
            thread.start();
        }

        private int port() {
            return server.getLocalPort();
        }

        @Override
        public void close() throws Exception {
            server.close();
            thread.join(1000);
        }
    }

    @Test
    public void testKeepAliveRequestsAreRewrittenAndForwardedOnSameConnection() throws Exception {
        Origin origin = new Origin();
        io.netty.channel.EventLoopGroup group =
                new io.netty.channel.nio.NioEventLoopGroup(1);
        EmbeddedChannel client = null;
        try {
            RoutingSettings settings = RoutingSettings.parse("rule", "direct", "as-is",
                    RoutingSettings.defaults());
            RoutingTable table = new RoutingTable(
                    RuleCompiler.compile(Collections.<com.kdyzm.trojan.client.netty.routing.RoutingRule>emptyList()),
                    settings, GeoData.empty());
            HttpProxyInboundHandler handler = new HttpProxyInboundHandler(
                    new RuleEngine(() -> table, null), new OutboundManager(new ConfigProperties()), group, new RelayHandler());
            client = new EmbeddedChannel(handler);

            String authority = "127.0.0.1:" + origin.port();
            DefaultFullHttpRequest first = new DefaultFullHttpRequest(
                    HttpVersion.HTTP_1_1, HttpMethod.GET, "http://" + authority + "/one");
            first.headers().set("Host", authority);
            first.headers().set("Proxy-Connection", "keep-alive");
            client.writeInbound(first);

            assertTrue("源站应收到第一个请求", awaitRequests(origin, client, 1));
            String firstResponse = awaitResponse(client);
            assertTrue(firstResponse.startsWith("HTTP/1.1 200"));

            DefaultFullHttpRequest second = new DefaultFullHttpRequest(
                    HttpVersion.HTTP_1_1, HttpMethod.GET, "http://" + authority + "/two?x=1");
            second.headers().set("Host", authority);
            second.headers().set("Proxy-Authorization", "Basic xxx");
            client.writeInbound(second);

            assertTrue("源站应收到第二个请求", awaitRequests(origin, client, 2));
            String secondResponse = awaitResponse(client);
            assertTrue(secondResponse.startsWith("HTTP/1.1 200"));

            String firstHead;
            String secondHead;
            synchronized (origin.requests) {
                firstHead = origin.requests.get(0);
                secondHead = origin.requests.get(1);
            }
            assertTrue(firstHead.startsWith("GET /one HTTP/1.1"));
            assertFalse("代理逐跳头不能转发给源站", firstHead.contains("Proxy-Connection"));
            assertTrue(secondHead.startsWith("GET /two?x=1 HTTP/1.1"));
            assertFalse("代理认证头不能转发给源站", secondHead.contains("Proxy-Authorization"));
            assertFalse(secondHead.contains("http://"));
        } finally {
            if (client != null) {
                client.finishAndReleaseAll();
            }
            group.shutdownGracefully().syncUninterruptibly();
            origin.close();
        }
    }

    @Test
    public void testHttpPipelineForwardsRawResponses() throws Exception {
        Origin origin = new Origin();
        io.netty.channel.EventLoopGroup group =
                new io.netty.channel.nio.NioEventLoopGroup(1);
        EmbeddedChannel client = null;
        try {
            RoutingSettings settings = RoutingSettings.parse("rule", "direct", "as-is",
                    RoutingSettings.defaults());
            RoutingTable table = new RoutingTable(
                    RuleCompiler.compile(Collections.<com.kdyzm.trojan.client.netty.routing.RoutingRule>emptyList()),
                    settings, GeoData.empty());
            HttpProxyInboundHandler handler = new HttpProxyInboundHandler(
                    new RuleEngine(() -> table, null), new OutboundManager(new ConfigProperties()), group, new RelayHandler());
            client = new EmbeddedChannel(new io.netty.handler.codec.http.HttpRequestDecoder(), new LocalResponseEncoder(), handler,
                    new RelayHandler());

            String authority = "127.0.0.1:" + origin.port();
            String raw = "GET http://" + authority + "/one HTTP/1.1\r\n"
                    + "Host: " + authority + "\r\nProxy-Connection: keep-alive\r\n\r\n";
            client.writeInbound(io.netty.buffer.Unpooled.copiedBuffer(raw, CharsetUtil.US_ASCII));

            assertTrue(awaitRequests(origin, client, 1));
            String response = awaitResponse(client);
            assertTrue("响应应经原始字节写回: " + response, response.startsWith("HTTP/1.1 200"));
            assertTrue(origin.requests.get(0).startsWith("GET /one HTTP/1.1"));
        } finally {
            if (client != null) {
                client.finishAndReleaseAll();
            }
            group.shutdownGracefully().syncUninterruptibly();
            origin.close();
        }
    }

    @Test
    public void testUpgradeSwitchesToRawRelay() throws Exception {
        UpgradeOrigin origin = new UpgradeOrigin();
        io.netty.channel.EventLoopGroup group =
                new io.netty.channel.nio.NioEventLoopGroup(1);
        EmbeddedChannel client = null;
        try {
            RoutingSettings settings = RoutingSettings.parse("rule", "direct", "as-is",
                    RoutingSettings.defaults());
            RoutingTable table = new RoutingTable(
                    RuleCompiler.compile(Collections.<com.kdyzm.trojan.client.netty.routing.RoutingRule>emptyList()),
                    settings, GeoData.empty());
            RelayHandler relay = new RelayHandler();
            HttpProxyInboundHandler handler = new HttpProxyInboundHandler(
                    new RuleEngine(() -> table, null), new OutboundManager(new ConfigProperties()), group, relay);
            client = new EmbeddedChannel(new io.netty.handler.codec.http.HttpRequestDecoder(), new LocalResponseEncoder(), handler, relay);

            String authority = "127.0.0.1:" + origin.port();
            String raw = "GET http://" + authority + "/ws HTTP/1.1\r\n"
                    + "Host: " + authority + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n";
            client.writeInbound(io.netty.buffer.Unpooled.copiedBuffer(raw, CharsetUtil.US_ASCII));

            assertTrue("源站应收到 Upgrade 请求", awaitCondition(() -> origin.requestSeen, client));
            String response = awaitResponse(client);
            assertTrue(response.startsWith("HTTP/1.1 101"));

            client.writeInbound(io.netty.buffer.Unpooled.copiedBuffer("PING", CharsetUtil.US_ASCII));
            assertTrue("Upgrade 后应切换为原始双向透传", awaitCondition(() -> origin.raw.contains("PING"), client));
            String echo = awaitRaw(client, 4);
            assertTrue(echo.contains("PING"));
        } finally {
            if (client != null) {
                client.finishAndReleaseAll();
            }
            group.shutdownGracefully().syncUninterruptibly();
            origin.close();
        }
    }

    @Test
    public void testTargetChangeReconnectsTransparently() throws Exception {
        Origin originOne = new Origin();
        Origin originTwo = new Origin();
        io.netty.channel.EventLoopGroup group =
                new io.netty.channel.nio.NioEventLoopGroup(1);
        EmbeddedChannel client = null;
        try {
            RoutingSettings settings = RoutingSettings.parse("rule", "direct", "as-is",
                    RoutingSettings.defaults());
            RoutingTable table = new RoutingTable(
                    RuleCompiler.compile(Collections.<com.kdyzm.trojan.client.netty.routing.RoutingRule>emptyList()),
                    settings, GeoData.empty());
            HttpProxyInboundHandler handler = new HttpProxyInboundHandler(
                    new RuleEngine(() -> table, null), new OutboundManager(new ConfigProperties()), group, new RelayHandler());
            client = new EmbeddedChannel(handler);

            String firstAuthority = "127.0.0.1:" + originOne.port();
            DefaultFullHttpRequest first = new DefaultFullHttpRequest(
                    HttpVersion.HTTP_1_1, HttpMethod.GET, "http://" + firstAuthority + "/one");
            first.headers().set("Host", firstAuthority);
            client.writeInbound(first);
            assertTrue(awaitRequests(originOne, client, 1));
            assertTrue(awaitResponse(client).startsWith("HTTP/1.1 200"));

            String secondAuthority = "127.0.0.1:" + originTwo.port();
            DefaultFullHttpRequest second = new DefaultFullHttpRequest(
                    HttpVersion.HTTP_1_1, HttpMethod.GET, "http://" + secondAuthority + "/two");
            second.headers().set("Host", secondAuthority);
            client.writeInbound(second);

            assertTrue("切换目标后应在新连接上转发", awaitRequests(originTwo, client, 1));
            assertTrue(awaitResponse(client).startsWith("HTTP/1.1 200"));
            assertTrue("旧目标不应收到第二个请求", originOne.requests.size() == 1);
            assertTrue(originTwo.requests.get(0).startsWith("GET /two HTTP/1.1"));
        } finally {
            if (client != null) {
                client.finishAndReleaseAll();
            }
            group.shutdownGracefully().syncUninterruptibly();
            originOne.close();
            originTwo.close();
        }
    }

    /** 极简 WebSocket origin：回 101 后原样回显后续字节。 */
    private static final class UpgradeOrigin implements AutoCloseable {
        private final ServerSocket server;
        private final Thread thread;
        private volatile boolean requestSeen;
        private final List<String> raw = Collections.synchronizedList(new ArrayList<String>());

        private UpgradeOrigin() throws IOException {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            thread = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(10000);
                    InputStream in = socket.getInputStream();
                    OutputStream out = socket.getOutputStream();
                    StringBuilder buffer = new StringBuilder();
                    byte[] bytes = new byte[4096];
                    boolean upgraded = false;
                    int read;
                    while ((read = in.read(bytes)) != -1) {
                        if (!upgraded) {
                            buffer.append(new String(bytes, 0, read, StandardCharsets.UTF_8));
                            int end = buffer.indexOf("\r\n\r\n");
                            if (end < 0) {
                                continue;
                            }
                            requestSeen = true;
                            out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n"
                                    + "Connection: Upgrade\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                            out.flush();
                            byte[] rest = buffer.substring(end + 4)
                                    .getBytes(StandardCharsets.UTF_8);
                            if (rest.length > 0) {
                                out.write(rest);
                                out.flush();
                            }
                            upgraded = true;
                        } else {
                            String data = new String(bytes, 0, read, StandardCharsets.UTF_8);
                            raw.add(data);
                            out.write(bytes, 0, read);
                            out.flush();
                        }
                    }
                } catch (IOException ignored) {
                }
            }, "upgrade-origin");
            thread.setDaemon(true);
            thread.start();
        }

        private int port() {
            return server.getLocalPort();
        }

        @Override
        public void close() throws Exception {
            server.close();
            thread.join(1000);
        }
    }

    private boolean awaitCondition(java.util.function.BooleanSupplier condition, EmbeddedChannel client)
            throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            client.runPendingTasks();
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10);
        }
        return condition.getAsBoolean();
    }

    private String awaitRaw(EmbeddedChannel client, int minBytes) throws Exception {
        StringBuilder data = new StringBuilder();
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            client.runPendingTasks();
            Object out;
            while ((out = client.readOutbound()) != null) {
                if (out instanceof ByteBuf) {
                    data.append(((ByteBuf) out).toString(CharsetUtil.UTF_8));
                    ((ByteBuf) out).release();
                } else {
                    ReferenceCountUtil.release(out);
                }
            }
            if (data.length() >= minBytes) {
                return data.toString();
            }
            Thread.sleep(10);
        }
        return data.toString();
    }

    private boolean awaitRequests(Origin origin, EmbeddedChannel client, int expected) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            client.runPendingTasks();
            if (origin.requests.size() >= expected) {
                return true;
            }
            Thread.sleep(10);
        }
        return origin.requests.size() >= expected;
    }

    private String awaitResponse(EmbeddedChannel client) throws Exception {
        StringBuilder response = new StringBuilder();
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            client.runPendingTasks();
            Object out;
            while ((out = client.readOutbound()) != null) {
                if (out instanceof ByteBuf) {
                    response.append(((ByteBuf) out).toString(CharsetUtil.UTF_8));
                    ((ByteBuf) out).release();
                } else {
                    ReferenceCountUtil.release(out);
                }
            }
            if (response.indexOf("\r\n\r\n") >= 0) {
                return response.toString();
            }
            Thread.sleep(10);
        }
        return response.toString();
    }
}
