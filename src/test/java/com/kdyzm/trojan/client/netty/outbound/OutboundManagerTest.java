package com.kdyzm.trojan.client.netty.outbound;

import com.kdyzm.trojan.client.netty.inbound.RelayHandler;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.proxy.NodeSource;
import com.kdyzm.trojan.client.netty.proxy.NodeStore;
import com.kdyzm.trojan.client.netty.proxy.ProtocolType;
import com.kdyzm.trojan.client.netty.proxy.ProxyNode;
import com.kdyzm.trojan.client.netty.singbox.CoreStatus;
import com.kdyzm.trojan.client.netty.singbox.SingBoxInstance;
import com.kdyzm.trojan.client.netty.singbox.SingBoxRuntime;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.handler.proxy.ProxyConnectException;
import io.netty.handler.proxy.Socks5ProxyHandler;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * OutboundManager 事务式切换、SingBoxOutbound 本地 SOCKS5 握手与 UnavailableOutbound 行为测试。
 */
public class OutboundManagerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testActivateNodeSwitchesToSingBoxOutbound() throws IOException {
        FakeSingBoxRuntime runtime = new FakeSingBoxRuntime();
        OutboundManager manager = new OutboundManager(config(), newStore(), runtime);
        ProxyNode node = vlessNode("node-1", "JP Reality");

        manager.activateNode(node);

        Outbound proxy = manager.proxy();
        assertTrue("激活节点后 proxy() 应为 SingBoxOutbound", proxy instanceof SingBoxOutbound);
        assertEquals("sing-box JP Reality(node-1) -> 127.0.0.1:18080", proxy.label());
        assertEquals(1, runtime.launched.size());
        assertSame(node, runtime.launched.get(0));
        assertEquals(1, runtime.activated.size());
        assertEquals(18080, runtime.activated.get(0).port());
        assertEquals(CoreStatus.State.RUNNING, manager.coreStatus().getState());
        assertEquals(Integer.valueOf(18080), manager.coreStatus().getLocalPort());
    }

    @Test
    public void testActivateNodeLaunchFailureKeepsNativeOutbound() {
        FakeSingBoxRuntime runtime = new FakeSingBoxRuntime();
        runtime.launchFailure = new IOException("sing-box 内核不可用");
        OutboundManager manager = new OutboundManager(config(), newStore(), runtime);

        try {
            manager.activateNode(vlessNode("node-1", "JP Reality"));
            fail("launch 失败应向上抛出 IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("sing-box 内核不可用"));
        }

        assertTrue("launch 失败后应保持原生出站", manager.proxy() instanceof NativeTrojanOutbound);
        assertTrue("launch 失败不应调用 activate", runtime.activated.isEmpty());
    }

    @Test
    public void testActivateNodeActivateFailureKeepsPreviousOutboundAndDiscardsNewInstance() throws IOException {
        FakeSingBoxRuntime runtime = new FakeSingBoxRuntime();
        OutboundManager manager = new OutboundManager(config(), newStore(), runtime);
        ProxyNode first = vlessNode("node-1", "JP Reality");

        runtime.activateFailure = new IllegalStateException("未知的 sing-box 实例");
        try {
            manager.activateNode(first);
            fail("activate 失败应转为 IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("未知的 sing-box 实例"));
        }
        assertTrue("activate 失败后应保持原原生出站", manager.proxy() instanceof NativeTrojanOutbound);
        assertEquals("activate 失败时应丢弃新启动实例", 1, runtime.discarded.size());
        assertSame(runtime.lastLaunched, runtime.discarded.get(0));
        assertEquals("丢弃新实例不应停止旧实例（此时无旧实例）", 0, runtime.stopCurrentCount);

        runtime.activateFailure = null;
        manager.activateNode(first);
        SingBoxInstance firstInstance = runtime.currentInstance;
        assertTrue(manager.proxy() instanceof SingBoxOutbound);
        assertNotNull(firstInstance);

        runtime.activateFailure = new IllegalStateException("激活失败");
        try {
            manager.activateNode(vlessNode("node-2", "US Node"));
            fail("activate 失败应转为 IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("激活失败"));
        }
        assertEquals("activate 失败后应保持原 sing-box 出站",
                "sing-box JP Reality(node-1) -> 127.0.0.1:" + firstInstance.port(), manager.proxy().label());
        assertEquals(2, runtime.discarded.size());
        assertSame(runtime.lastLaunched, runtime.discarded.get(1));
        assertSame("丢弃新实例后旧当前实例应保持不变", firstInstance, runtime.currentInstance);
        assertEquals(0, runtime.stopCurrentCount);
    }

    @Test
    public void testActivateNodeFactoryFailureDiscardsNewInstance() throws IOException {
        FakeSingBoxRuntime runtime = new FakeSingBoxRuntime();
        OutboundManager manager = new OutboundManager(config(), newStore(), runtime,
                (node, instance) -> {
                    throw new IllegalStateException("工厂异常");
                });

        try {
            manager.activateNode(vlessNode("node-1", "JP Reality"));
            fail("工厂异常应转为 IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("工厂异常"));
        }

        assertTrue(manager.proxy() instanceof NativeTrojanOutbound);
        assertEquals(1, runtime.launched.size());
        assertEquals(1, runtime.discarded.size());
        assertSame(runtime.lastLaunched, runtime.discarded.get(0));
        assertEquals(0, runtime.stopCurrentCount);
    }

    @Test
    public void testActivateNodeFactoryReturningNullDiscardsNewInstance() throws IOException {
        FakeSingBoxRuntime runtime = new FakeSingBoxRuntime();
        OutboundManager manager = new OutboundManager(config(), newStore(), runtime,
                (node, instance) -> null);

        try {
            manager.activateNode(vlessNode("node-1", "JP Reality"));
            fail("工厂返回 null 应转为 IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("工厂返回空值"));
        }

        assertTrue(manager.proxy() instanceof NativeTrojanOutbound);
        assertEquals(1, runtime.discarded.size());
        assertSame(runtime.lastLaunched, runtime.discarded.get(0));
    }

    @Test
    public void testActivateNativeSwitchesBackAndStopsRuntime() throws IOException {
        FakeSingBoxRuntime runtime = new FakeSingBoxRuntime();
        OutboundManager manager = new OutboundManager(config(), newStore(), runtime);
        manager.activateNode(vlessNode("node-1", "JP Reality"));

        manager.activateNative();

        assertTrue("activateNative 后应恢复原生出站", manager.proxy() instanceof NativeTrojanOutbound);
        assertEquals("activateNative 必须停止当前 sing-box 实例", 1, runtime.stopCurrentCount);
        assertEquals(CoreStatus.State.STOPPED, manager.coreStatus().getState());
    }

    @Test
    public void testPrepareStartupMarksUnavailableAndActivateNodeRecovers() throws IOException {
        FakeSingBoxRuntime runtime = new FakeSingBoxRuntime();
        OutboundManager manager = new OutboundManager(config(), newStore(), runtime);
        ProxyNode node = vlessNode("node-1", "JP Reality");

        manager.prepareStartup(node);

        assertTrue("prepareStartup 非原生节点应置为不可用出站", manager.proxy() instanceof UnavailableOutbound);
        assertEquals("unavailable", manager.proxy().label());
        assertConnectFailsWithReason(manager.proxy(), "sing-box 节点正在启动");

        manager.activateNode(node);
        assertTrue("启动成功后应切换为 SingBoxOutbound", manager.proxy() instanceof SingBoxOutbound);
        assertEquals("sing-box JP Reality(node-1) -> 127.0.0.1:18080", manager.proxy().label());
    }

    @Test
    public void testPrepareStartupFailureKeepsUnavailableOutbound() throws IOException {
        FakeSingBoxRuntime runtime = new FakeSingBoxRuntime();
        runtime.launchFailure = new IOException("启动超时");
        OutboundManager manager = new OutboundManager(config(), newStore(), runtime);
        ProxyNode node = vlessNode("node-1", "JP Reality");

        manager.prepareStartup(node);
        try {
            manager.activateNode(node);
            fail("启动失败应抛出 IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("启动超时"));
        }

        assertTrue("启动失败后保持不可用占位而非回退原生",
                manager.proxy() instanceof UnavailableOutbound);
        assertConnectFailsWithReason(manager.proxy(), "sing-box 节点正在启动");
    }

    @Test
    public void testPrepareStartupIgnoresNullOrNativeNode() {
        OutboundManager manager = new OutboundManager(config());
        Outbound before = manager.proxy();

        manager.prepareStartup(null);
        assertSame(before, manager.proxy());

        ProxyNode nativeNode = ProxyNode.builder()
                .id("native-trojan").name("原生 Trojan").protocol(ProtocolType.TROJAN)
                .server("trojan.example.com").port(443).source(NodeSource.NATIVE)
                .password("s3cr3t-password").build();
        manager.prepareStartup(nativeNode);
        assertSame(before, manager.proxy());
        assertTrue(manager.proxy() instanceof NativeTrojanOutbound);
    }

    @Test
    public void testNativeOutboundLabelDoesNotExposePassword() {
        ConfigProperties config = config();
        config.setTrojanPassword("s3cr3t-password");
        OutboundManager manager = new OutboundManager(config);

        assertEquals("native-trojan trojan.example.com:443", manager.proxy().label());
        assertFalse("label 不能泄露 Trojan 密码", manager.proxy().label().contains("s3cr3t-password"));
    }

    @Test
    public void testLegacyConstructorReturnsNotRequiredCoreStatusAndRejectsSingBoxActivation() {
        OutboundManager manager = new OutboundManager(config());

        assertEquals(CoreStatus.State.NOT_REQUIRED, manager.coreStatus().getState());
        try {
            manager.activateNode(vlessNode("node-1", "JP Reality"));
            fail("无 runtime 时 activateNode 应失败");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("sing-box"));
        }
        assertTrue(manager.proxy() instanceof NativeTrojanOutbound);
    }

    @Test
    public void testActivateNodeValidatesBeforeLaunch() throws IOException {
        FakeSingBoxRuntime runtime = new FakeSingBoxRuntime();
        OutboundManager manager = new OutboundManager(config(), newStore(), runtime);
        ProxyNode invalid = ProxyNode.builder()
                .id("bad").name("").protocol(ProtocolType.VLESS).server("jp.example.com").port(443)
                .uuid("11111111-1111-1111-1111-111111111111").build();

        try {
            manager.activateNode(invalid);
            fail("无效节点应抛 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("名称"));
        }
        assertTrue("校验失败不应启动内核", runtime.launched.isEmpty());
        assertTrue(manager.proxy() instanceof NativeTrojanOutbound);
    }

    @Test
    public void testSuccessfulSwitchClosesAllLocalConnections() throws IOException {
        FakeSingBoxRuntime runtime = new FakeSingBoxRuntime();
        AtomicInteger closeCalls = new AtomicInteger();
        OutboundManager manager = new OutboundManager(config(), newStore(), runtime, null, () -> {
            closeCalls.incrementAndGet();
            return 3;
        });

        manager.activateNode(vlessNode("node-1", "JP Reality"));
        assertEquals("切换到 sing-box 节点成功后应断开本地连接", 1, closeCalls.get());

        manager.activateNative();
        assertEquals("切回原生 Trojan 成功后应断开本地连接", 2, closeCalls.get());
    }

    @Test
    public void testFailedSwitchDoesNotCloseLocalConnections() {
        FakeSingBoxRuntime runtime = new FakeSingBoxRuntime();
        AtomicInteger closeCalls = new AtomicInteger();
        OutboundManager manager = new OutboundManager(config(), newStore(), runtime, null, () -> {
            closeCalls.incrementAndGet();
            return 1;
        });

        runtime.launchFailure = new IOException("sing-box 内核不可用");
        try {
            manager.activateNode(vlessNode("node-1", "JP Reality"));
            fail("launch 失败应抛出 IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("sing-box"));
        }
        assertEquals("切换失败不应断开现有连接", 0, closeCalls.get());

        runtime.launchFailure = null;
        runtime.activateFailure = new IllegalStateException("激活失败");
        try {
            manager.activateNode(vlessNode("node-1", "JP Reality"));
            fail("activate 失败应抛出 IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("激活失败"));
        }
        assertEquals("activate 失败回滚时不应断开现有连接", 0, closeCalls.get());
    }

    @Test
    public void testPrepareStartupDoesNotCloseLocalConnections() {
        FakeSingBoxRuntime runtime = new FakeSingBoxRuntime();
        AtomicInteger closeCalls = new AtomicInteger();
        OutboundManager manager = new OutboundManager(config(), newStore(), runtime, null, () -> {
            closeCalls.incrementAndGet();
            return 1;
        });

        manager.prepareStartup(vlessNode("node-1", "JP Reality"));
        assertEquals("启动占位阶段不应断开连接", 0, closeCalls.get());
    }

    @Test
    public void testActivatesNativeWithoutCloserWorks() throws IOException {
        OutboundManager manager = new OutboundManager(config());
        manager.activateNative();
        assertTrue(manager.proxy() instanceof NativeTrojanOutbound);
    }

    @Test
    public void testSingBoxOutboundLabel() {
        SingBoxOutbound outbound = new SingBoxOutbound("node-9", "节点九", 1080);
        assertEquals("sing-box 节点九(node-9) -> 127.0.0.1:1080", outbound.label());
    }

    @Test
    public void testSingBoxOutboundUsesLocalSocks5AndPreservesTargetDomain() throws Exception {
        try (Socks5TestServer server = new Socks5TestServer()) {
            EventLoopGroup group = new NioEventLoopGroup(1);
            EmbeddedChannel client = new EmbeddedChannel();
            CountDownLatch forwarded = new CountDownLatch(1);
            AtomicInteger forwardedByte = new AtomicInteger(-1);
            ChannelHandler preRelay = new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                    if (msg instanceof ByteBuf) {
                        ByteBuf buf = (ByteBuf) msg;
                        if (buf.isReadable()) {
                            forwardedByte.set(buf.getUnsignedByte(buf.readerIndex()));
                        }
                    }
                    forwarded.countDown();
                    super.channelRead(ctx, msg);
                }
            };
            try {
                SingBoxOutbound outbound = new SingBoxOutbound("node-1", "JP 节点", server.port());
                OutboundRequest request = new OutboundRequest("target.invalid", 8443, group, client, preRelay);
                ChannelFuture connectFuture = outbound.connect(request).sync();
                assertTrue("sync 返回时应已成功完成 SOCKS5 握手", connectFuture.isSuccess());
                Channel channel = connectFuture.channel();

                Socks5ProxyHandler proxyHandler = channel.pipeline().get(Socks5ProxyHandler.class);
                assertNotNull("出站 pipeline 应包含 Socks5ProxyHandler", proxyHandler);
                assertTrue("connect future 成功时应已完成 SOCKS5 握手", proxyHandler.connectFuture().isDone());
                assertTrue(proxyHandler.connectFuture().isSuccess());
                assertTrue("本地 SOCKS5 服务端应收到 CONNECT 请求", server.awaitRequest(5, TimeUnit.SECONDS));
                assertNull("SOCKS5 测试服务端不应出现异常: " + server.error, server.error);
                assertEquals("未解析目标应以域名形式（ATYP=3）交给 sing-box", 0x03, server.addressType);
                assertEquals("target.invalid", server.targetHost);
                assertEquals(8443, server.targetPort);

                List<ChannelHandler> handlers = new ArrayList<ChannelHandler>(channel.pipeline().toMap().values());
                assertTrue("协议 handler 应在最前", handlers.get(0) instanceof Socks5ProxyHandler);
                assertSame("preRelayHandler 应位于协议 handler 之后", preRelay, handlers.get(1));
                assertTrue("RelayHandler 应在最后", handlers.get(2) instanceof RelayHandler);

                assertTrue("握手完成后的数据应经过 preRelayHandler",
                        forwarded.await(5, TimeUnit.SECONDS));
                assertEquals(0x7F, forwardedByte.get());

                channel.close().syncUninterruptibly();
            } finally {
                group.shutdownGracefully(0, 100, TimeUnit.MILLISECONDS).syncUninterruptibly();
                client.finishAndReleaseAll();
            }
        }
    }

    @Test
    public void testSingBoxOutboundFailsWhenSocks5HandshakeRejected() throws Exception {
        try (Socks5TestServer server = new Socks5TestServer((byte) 0x01)) {
            EventLoopGroup group = new NioEventLoopGroup(1);
            EmbeddedChannel client = new EmbeddedChannel();
            try {
                SingBoxOutbound outbound = new SingBoxOutbound("node-1", "JP 节点", server.port());
                OutboundRequest request = new OutboundRequest("target.invalid", 8443, group, client, null);
                ChannelFuture future = outbound.connect(request);

                assertTrue("握手失败时 connect future 应在超时内完成", future.await(5, TimeUnit.SECONDS));
                assertFalse("SOCKS5 握手被拒绝时 connect future 应失败", future.isSuccess());
                assertTrue("失败原因应为 ProxyConnectException，实际为: " + future.cause(),
                        future.cause() instanceof ProxyConnectException);
                future.channel().close().syncUninterruptibly();
            } finally {
                group.shutdownGracefully(0, 100, TimeUnit.MILLISECONDS).syncUninterruptibly();
                client.finishAndReleaseAll();
            }
        }
    }

    @Test
    public void testSingBoxOutboundFailsWhenLocalPortRefused() throws Exception {
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            unusedPort = socket.getLocalPort();
        }
        EventLoopGroup group = new NioEventLoopGroup(1);
        EmbeddedChannel client = new EmbeddedChannel();
        try {
            SingBoxOutbound outbound = new SingBoxOutbound("node-1", "JP 节点", unusedPort);
            OutboundRequest request = new OutboundRequest("target.invalid", 8443, group, client, null);
            ChannelFuture future = outbound.connect(request);

            assertTrue("本地端口拒绝连接时 connect future 应在超时内完成", future.await(5, TimeUnit.SECONDS));
            assertFalse("本地端口拒绝连接时 connect future 应失败", future.isSuccess());
            assertNotNull("失败 future 应带 cause", future.cause());
        } finally {
            group.shutdownGracefully(0, 100, TimeUnit.MILLISECONDS).syncUninterruptibly();
            client.finishAndReleaseAll();
        }
    }

    private static void assertConnectFailsWithReason(Outbound outbound, String expectedReason) {
        EmbeddedChannel client = new EmbeddedChannel();
        try {
            OutboundRequest request = new OutboundRequest("example.com", 80, client.eventLoop(), client, null);
            ChannelFuture future = outbound.connect(request);
            assertTrue("UnavailableOutbound.connect 应返回已完成的失败 future", future.isDone());
            assertFalse(future.isSuccess());
            assertTrue(future.cause() instanceof IllegalStateException);
            assertEquals(expectedReason, future.cause().getMessage());
        } finally {
            client.finishAndReleaseAll();
        }
    }

    private ConfigProperties config() {
        ConfigProperties config = new ConfigProperties();
        config.setTrojanServerHost("trojan.example.com");
        config.setTrojanServerPort(443);
        config.setTrojanPassword("s3cr3t-password");
        return config;
    }

    private NodeStore newStore() {
        NodeStore store = new NodeStore(tempFolder.getRoot().toPath().resolve("nodes.yml"));
        store.load();
        return store;
    }

    private static ProxyNode vlessNode(String id, String name) {
        return ProxyNode.builder()
                .id(id)
                .name(name)
                .protocol(ProtocolType.VLESS)
                .server("jp.example.com")
                .port(443)
                .source(NodeSource.MANUAL)
                .uuid("11111111-1111-1111-1111-111111111111")
                .build();
    }

    /**
     * 可配置成功/失败的 fake SingBoxRuntime：记录调用并更新状态快照。
     */
    private static final class FakeSingBoxRuntime implements SingBoxRuntime {

        private final List<ProxyNode> launched = new ArrayList<ProxyNode>();
        private final List<SingBoxInstance> activated = new ArrayList<SingBoxInstance>();
        private final List<SingBoxInstance> discarded = new ArrayList<SingBoxInstance>();
        private SingBoxInstance lastLaunched;
        private SingBoxInstance currentInstance;
        private int stopCurrentCount;
        private int nextPort = 18080;
        private IOException launchFailure;
        private RuntimeException activateFailure;
        private CoreStatus status = new CoreStatus(CoreStatus.State.STOPPED, "windows-amd64",
                "C:/sing-box.exe", "1.14.12", null, null);

        @Override
        public SingBoxInstance launch(ProxyNode node) throws IOException {
            launched.add(node);
            if (launchFailure != null) {
                throw launchFailure;
            }
            lastLaunched = new SingBoxInstance(nextPort++, 4321L, node);
            return lastLaunched;
        }

        @Override
        public void activate(SingBoxInstance instance) {
            if (activateFailure != null) {
                throw activateFailure;
            }
            activated.add(instance);
            currentInstance = instance;
            status = new CoreStatus(CoreStatus.State.RUNNING, "windows-amd64",
                    "C:/sing-box.exe", "1.14.12", null, instance.port());
        }

        @Override
        public void stopCurrent() {
            stopCurrentCount++;
            currentInstance = null;
            status = new CoreStatus(CoreStatus.State.STOPPED, "windows-amd64",
                    "C:/sing-box.exe", "1.14.12", null, null);
        }

        @Override
        public void discard(SingBoxInstance instance) {
            discarded.add(instance);
            //只清理目标实例；若目标不是当前实例则不得影响旧 current
            if (instance == currentInstance) {
                currentInstance = null;
            }
        }

        @Override
        public CoreStatus status() {
            return status;
        }
    }

    /**
     * 极简本地 SOCKS5 服务端（仅 NO_AUTH + CONNECT），用于验证 SingBoxOutbound 的握手与域名透传。
     */
    private static final class Socks5TestServer implements AutoCloseable {

        private final ServerSocket serverSocket;
        private final Thread thread;
        private final CountDownLatch requestLatch = new CountDownLatch(1);
        private final byte replyStatus;
        private volatile Socket acceptedSocket;
        private volatile boolean closed;
        private volatile int addressType = -1;
        private volatile String targetHost;
        private volatile int targetPort = -1;
        private volatile String error;

        Socks5TestServer() throws IOException {
            this((byte) 0x00);
        }

        Socks5TestServer(byte replyStatus) throws IOException {
            this.replyStatus = replyStatus;
            serverSocket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(this::serve, "socks5-test-server");
            thread.setDaemon(true);
            thread.start();
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        boolean awaitRequest(long timeout, TimeUnit unit) throws InterruptedException {
            return requestLatch.await(timeout, unit);
        }

        private void serve() {
            try (Socket socket = serverSocket.accept()) {
                acceptedSocket = socket;
                socket.setSoTimeout(5000);
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();

                int version = in.read();
                int methodCount = in.read();
                if (version != 5 || methodCount < 1) {
                    throw new IOException("unexpected greeting: " + version + "/" + methodCount);
                }
                readFully(in, new byte[methodCount]);
                out.write(new byte[]{5, 0});
                out.flush();

                int ver = in.read();
                int cmd = in.read();
                int rsv = in.read();
                int atyp = in.read();
                if (ver != 5 || cmd != 1) {
                    throw new IOException("unexpected connect request: " + ver + "/" + cmd + "/" + rsv);
                }
                addressType = atyp;
                if (atyp == 0x03) {
                    int len = in.read();
                    byte[] hostBytes = new byte[len];
                    readFully(in, hostBytes);
                    targetHost = new String(hostBytes, StandardCharsets.UTF_8);
                } else if (atyp == 0x01) {
                    byte[] addr = new byte[4];
                    readFully(in, addr);
                    targetHost = InetAddress.getByAddress(addr).getHostAddress();
                } else if (atyp == 0x04) {
                    byte[] addr = new byte[16];
                    readFully(in, addr);
                    targetHost = InetAddress.getByAddress(addr).getHostAddress();
                } else {
                    throw new IOException("unexpected atyp: " + atyp);
                }
                int high = in.read();
                int low = in.read();
                if (high < 0 || low < 0) {
                    throw new IOException("unexpected EOF at port");
                }
                targetPort = ((high & 0xff) << 8) | (low & 0xff);
                requestLatch.countDown();

                out.write(new byte[]{5, replyStatus, 0, 1, 0, 0, 0, 0, 0, 0});
                out.flush();
                if (replyStatus == 0) {
                    Thread.sleep(150);
                    out.write(0x7F);
                    out.flush();
                }

                byte[] buffer = new byte[256];
                while (in.read(buffer) != -1) {
                    // 等待客户端关闭连接
                }
            } catch (IOException | InterruptedException e) {
                if (!closed) {
                    error = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
            }
        }

        private static void readFully(InputStream in, byte[] buffer) throws IOException {
            int offset = 0;
            while (offset < buffer.length) {
                int read = in.read(buffer, offset, buffer.length - offset);
                if (read < 0) {
                    throw new IOException("unexpected EOF");
                }
                offset += read;
            }
        }

        @Override
        public void close() throws IOException {
            closed = true;
            Socket socket = acceptedSocket;
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // 忽略关闭异常
                }
            }
            serverSocket.close();
            thread.interrupt();
        }
    }
}
