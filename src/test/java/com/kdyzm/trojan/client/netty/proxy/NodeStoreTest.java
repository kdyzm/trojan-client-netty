package com.kdyzm.trojan.client.netty.proxy;

import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.properties.DataPaths;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class NodeStoreTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testMissingFileReturnsEmptyCatalogWithNativeActive() {
        Path file = tempFolder.getRoot().toPath().resolve("nodes.yml");
        NodeStore store = new NodeStore(file);

        store.load();
        NodeCatalog catalog = store.snapshot();

        assertNotNull(catalog);
        assertTrue(catalog.getNodes().isEmpty());
        assertTrue(catalog.getSubscriptions().isEmpty());
        assertEquals(NativeNode.NATIVE_ID, catalog.getActiveNodeId());
        assertFalse(Files.exists(file));
    }

    @Test
    public void testSaveAndLoadRoundTripsAllFieldsAndSpecialCharacters() throws IOException {
        Path file = tempFolder.getRoot().toPath().resolve("data").resolve("nodes.yml");

        String tricky = "p@ss:word #1 \"quoted\" 'single' \\backslash: - [x] {y} & * !";
        ProxyNode vless = ProxyNode.builder()
                .id("0f8fad5b-d9cb-469f-a165-70867728950e")
                .name("JP-Reality:01 #\"筑波\"")
                .protocol(ProtocolType.VLESS)
                .server("jp.example.com")
                .port(443)
                .source(NodeSource.SUBSCRIPTION)
                .subscriptionId("sub-a")
                .sourceKey("sha256:abc123#2")
                .uuid("b831381d-6324-4d53-ad4f-8cda48b30811")
                .flow("xtls-rprx-vision")
                .transport("tcp")
                .security("reality")
                .sni("www.microsoft.com")
                .fingerprint("chrome")
                .publicKey("PubKey_with-chars:123")
                .shortId("a1b2c3d4")
                .allowInsecure(true)
                .wsPath("/ws?ed=2048")
                .wsHost("ws.example.com")
                .alpn("h2,http/1.1")
                .build();

        ProxyNode hysteria2 = ProxyNode.builder()
                .id("11111111-2222-3333-4444-555555555555")
                .name("HY2 日本 #2")
                .protocol(ProtocolType.HYSTERIA2)
                .server("hy2.example.com")
                .port(8443)
                .source(NodeSource.MANUAL)
                .password(tricky)
                .sni("hy2.example.com")
                .allowInsecure(true)
                .obfsType("salamander")
                .obfsPassword("obfs:p#w'ss")
                .upMbps(100)
                .downMbps(250)
                .portHopping("35000-39000")
                .pinSha256("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef")
                .alpn("h3")
                .build();

        ProxyNode trojan = ProxyNode.builder()
                .id("22222222-3333-4444-5555-666666666666")
                .name("Trojan 自建")
                .protocol(ProtocolType.TROJAN)
                .server("trojan.example.com")
                .port(443)
                .source(NodeSource.SUBSCRIPTION)
                .subscriptionId("sub-b")
                .sourceKey("sha256:def456")
                .password("tro:jan#pa'ss\"word")
                .sni("trojan.example.com")
                .allowInsecure(false)
                .alpn("h2")
                .build();

        //无协议字段的最小节点：验证可选字段 null 往返仍为 null
        ProxyNode minimal = ProxyNode.builder()
                .id("33333333-4444-5555-6666-777777777777")
                .name("Minimal")
                .protocol(ProtocolType.VLESS)
                .server("min.example.com")
                .port(80)
                .source(NodeSource.MANUAL)
                .build();

        Subscription subA = new Subscription("sub-a", "机场订阅 A",
                "https://sub.example.com/link?token=abc:def#x", 1798504771000L, null);
        Subscription subB = new Subscription("sub-b", "订阅 B #\"2\"",
                "https://b.example.com/sub", 1798504771999L, "上次更新失败: 连接超时 #1");

        NodeCatalog input = new NodeCatalog(
                Arrays.asList(vless, hysteria2, trojan, minimal),
                Arrays.asList(subA, subB),
                vless.getId());

        NodeStore store = new NodeStore(file);
        store.save(input);
        assertTrue(Files.isRegularFile(file));

        NodeStore reloaded = new NodeStore(file);
        reloaded.load();
        NodeCatalog actual = reloaded.snapshot();

        assertEquals(vless.getId(), actual.getActiveNodeId());
        assertEquals(4, actual.getNodes().size());
        assertNodeEquals(vless, actual.getNodes().get(0));
        assertNodeEquals(hysteria2, actual.getNodes().get(1));
        assertNodeEquals(trojan, actual.getNodes().get(2));
        assertNodeEquals(minimal, actual.getNodes().get(3));
        assertEquals(2, actual.getSubscriptions().size());
        assertSubscriptionEquals(subA, actual.getSubscriptions().get(0));
        assertSubscriptionEquals(subB, actual.getSubscriptions().get(1));

        //校验落盘 YAML 结构：顶层 version/activeNodeId/nodes/subscriptions，协议字段嵌套
        Map<String, Object> root = parseYaml(file);
        assertEquals(1, ((Number) root.get("version")).intValue());
        assertEquals(vless.getId(), root.get("activeNodeId"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rawNodes = (List<Map<String, Object>>) root.get("nodes");
        assertEquals(4, rawNodes.size());
        Map<String, Object> rawVless = rawNodes.get(0);
        assertEquals("VLESS", rawVless.get("protocol"));
        assertEquals("SUBSCRIPTION", rawVless.get("source"));
        assertFalse(rawVless.containsKey("uuid"));
        assertFalse(rawVless.containsKey("alpn"));
        Map<?, ?> vlessBlock = (Map<?, ?>) rawVless.get("vless");
        assertTrue(vlessBlock instanceof Map);
        assertEquals(vless.getUuid(), vlessBlock.get("uuid"));
        assertEquals("h2,http/1.1", vlessBlock.get("alpn"));
        assertEquals(Boolean.TRUE, vlessBlock.get("allowInsecure"));
        Map<?, ?> hy2Block = (Map<?, ?>) rawNodes.get(1).get("hysteria2");
        assertEquals("35000-39000", hy2Block.get("portHopping"));
        assertEquals(hysteria2.getPinSha256(), hy2Block.get("pinSha256"));
        Map<?, ?> trojanBlock = (Map<?, ?>) rawNodes.get(2).get("trojan");
        assertEquals(trojan.getPassword(), trojanBlock.get("password"));
        assertEquals("h2", trojanBlock.get("alpn"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rawSubs = (List<Map<String, Object>>) root.get("subscriptions");
        assertEquals(2, rawSubs.size());
        assertEquals("https://sub.example.com/link?token=abc:def#x", rawSubs.get(0).get("url"));
        assertFalse(rawSubs.get(0).containsKey("lastError"));
        assertEquals(subB.getLastError(), rawSubs.get(1).get("lastError"));
    }

    @Test
    public void testLoadFallsBackWhenActiveNodeMissing() throws IOException {
        Path file = tempFolder.getRoot().toPath().resolve("nodes.yml");
        String content = "version: 1\n"
                + "activeNodeId: ghost-node\n"
                + "nodes:\n"
                + "  - id: node-1\n"
                + "    name: Node 1\n"
                + "    protocol: TROJAN\n"
                + "    server: a.example.com\n"
                + "    port: 443\n"
                + "    source: MANUAL\n"
                + "    trojan:\n"
                + "      password: secret\n";
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        String before = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);

        NodeStore store = new NodeStore(file);
        store.load();
        NodeCatalog catalog = store.snapshot();

        assertEquals(NativeNode.NATIVE_ID, catalog.getActiveNodeId());
        assertEquals(1, catalog.getNodes().size());
        assertEquals("node-1", catalog.getNodes().get(0).getId());
        //load 只修正内存 active，不改写原文件
        assertEquals(before, new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
    }

    @Test
    public void testLoadUsesSafeConstructorAndRejectsGlobalYamlTags() throws IOException {
        Path file = tempFolder.getRoot().toPath().resolve("nodes.yml");
        String content = "!!java.util.LinkedHashMap\n"
                + "version: 1\n"
                + "activeNodeId: good-1\n"
                + "nodes:\n"
                + "  - id: good-1\n"
                + "    name: Good\n"
                + "    protocol: TROJAN\n"
                + "    server: good.example.com\n"
                + "    port: 443\n"
                + "    source: MANUAL\n"
                + "    trojan:\n"
                + "      password: secret\n";
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));

        NodeStore store = new NodeStore(file);
        store.load();

        assertTrue("全局 YAML 标签应被 SafeConstructor 拒绝并回退为空目录",
                store.snapshot().getNodes().isEmpty());
        assertEquals(NativeNode.NATIVE_ID, store.snapshot().getActiveNodeId());
    }

    @Test
    public void testLoadCorruptedYamlFallsBackWithoutOverwritingFile() throws IOException {
        Path file = tempFolder.getRoot().toPath().resolve("nodes.yml");
        String broken = "version: 1\n"
                + "activeNodeId: native-trojan\n"
                + "nodes:\n"
                + "  - id: \"unterminated\n"
                + "    port: [1, 2\n";
        Files.write(file, broken.getBytes(StandardCharsets.UTF_8));

        NodeStore store = new NodeStore(file);
        store.load();
        NodeCatalog catalog = store.snapshot();

        assertTrue(catalog.getNodes().isEmpty());
        assertTrue(catalog.getSubscriptions().isEmpty());
        assertEquals(NativeNode.NATIVE_ID, catalog.getActiveNodeId());
        assertEquals(broken, new String(Files.readAllBytes(file), StandardCharsets.UTF_8));

        //显式 save 后才覆盖损坏文件
        ProxyNode node = minimalTrojan("fixed-1", "Fixed");
        store.save(new NodeCatalog(Collections.singletonList(node), Collections.<Subscription>emptyList(),
                node.getId()));
        NodeStore reloaded = new NodeStore(file);
        reloaded.load();
        assertEquals(1, reloaded.snapshot().getNodes().size());
        assertEquals("fixed-1", reloaded.snapshot().getActiveNodeId());
    }

    @Test
    public void testLoadSkipsInvalidNodeEntriesAndKeepsValidOnes() throws IOException {
        Path file = tempFolder.getRoot().toPath().resolve("nodes.yml");
        String content = "version: 1\n"
                + "activeNodeId: good-1\n"
                + "nodes:\n"
                + "  - id: good-1\n"
                + "    name: Good\n"
                + "    protocol: HYSTERIA2\n"
                + "    server: good.example.com\n"
                + "    port: 8443\n"
                + "    source: MANUAL\n"
                + "    hysteria2:\n"
                + "      password: \"p:a#ss\"\n"
                + "  - id: bad-proto\n"
                + "    name: Bad\n"
                + "    protocol: SS\n"
                + "    server: bad.example.com\n"
                + "    port: 443\n"
                + "  - id: bad-port\n"
                + "    name: BadPort\n"
                + "    protocol: TROJAN\n"
                + "    server: bad.example.com\n"
                + "    port: 70000\n"
                + "  - just-a-string\n"
                + "  - name: NoId\n"
                + "    protocol: TROJAN\n"
                + "    server: noid.example.com\n"
                + "    port: 443\n"
                + "subscriptions:\n"
                + "  - id: sub-1\n"
                + "    name: Sub\n"
                + "    url: https://sub.example.com/x\n"
                + "    updatedAt: 123456789\n"
                + "  - bad-sub\n";
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));

        NodeStore store = new NodeStore(file);
        store.load();
        NodeCatalog catalog = store.snapshot();

        assertEquals("good-1", catalog.getActiveNodeId());
        assertEquals(1, catalog.getNodes().size());
        ProxyNode good = catalog.getNodes().get(0);
        assertEquals("good-1", good.getId());
        assertEquals("Good", good.getName());
        assertEquals(ProtocolType.HYSTERIA2, good.getProtocol());
        assertEquals("good.example.com", good.getServer());
        assertEquals(8443, good.getPort());
        assertEquals(NodeSource.MANUAL, good.getSource());
        assertEquals("p:a#ss", good.getPassword());
        assertFalse(good.isAllowInsecure());
        assertEquals(1, catalog.getSubscriptions().size());
        assertEquals("sub-1", catalog.getSubscriptions().get(0).getId());
        assertEquals(123456789L, catalog.getSubscriptions().get(0).getUpdatedAt());
        assertNull(catalog.getSubscriptions().get(0).getLastError());
    }

    @Test
    public void testNativeNodeFromConfig() {
        ConfigProperties properties = new ConfigProperties();
        properties.setTrojanServerHost("trojan.example.com");
        properties.setTrojanServerPort(443);
        properties.setTrojanPassword("p:a#ss'\"\\word");

        ProxyNode node = NativeNode.fromConfig(properties);

        assertEquals("native-trojan", NativeNode.NATIVE_ID);
        assertEquals(NativeNode.NATIVE_ID, node.getId());
        assertEquals("原生 Trojan", node.getName());
        assertEquals(ProtocolType.TROJAN, node.getProtocol());
        assertEquals(NodeSource.NATIVE, node.getSource());
        assertEquals("trojan.example.com", node.getServer());
        assertEquals(443, node.getPort());
        assertEquals("p:a#ss'\"\\word", node.getPassword());
        assertFalse(node.isAllowInsecure());
        assertNull(node.getUuid());
        assertNull(node.getSubscriptionId());
        assertNull(node.getSourceKey());
        assertNull(node.getAlpn());
    }

    @Test
    public void testSaveLeavesNoTempFilesAndNormalizesInvalidActiveNodeId() throws IOException {
        Path dir = tempFolder.newFolder("data").toPath();
        Path file = dir.resolve("nodes.yml");
        ProxyNode node = minimalTrojan("node-1", "Node 1");
        NodeStore store = new NodeStore(file);

        store.save(new NodeCatalog(Collections.singletonList(node), Collections.<Subscription>emptyList(),
                "missing-node"));

        assertEquals(NativeNode.NATIVE_ID, store.snapshot().getActiveNodeId());
        Map<String, Object> root = parseYaml(file);
        assertEquals(NativeNode.NATIVE_ID, root.get("activeNodeId"));
        assertNoTempFiles(dir);

        NodeStore reloaded = new NodeStore(file);
        reloaded.load();
        assertEquals(NativeNode.NATIVE_ID, reloaded.snapshot().getActiveNodeId());

        //空白 activeNodeId 同样规范为原生节点
        store.save(new NodeCatalog(Collections.singletonList(node), Collections.<Subscription>emptyList(), "  "));
        assertEquals(NativeNode.NATIVE_ID, store.snapshot().getActiveNodeId());
        assertNoTempFiles(dir);
    }

    @Test
    public void testSaveFailureThrowsIOExceptionAndPreservesExistingTarget() throws IOException {
        Path dir = tempFolder.newFolder("blocked").toPath();
        Path target = dir.resolve("nodes.yml");
        Files.createDirectory(target);
        Path marker = target.resolve("marker.txt");
        Files.write(marker, "keep".getBytes(StandardCharsets.UTF_8));

        NodeStore store = new NodeStore(target);
        NodeCatalog catalog = new NodeCatalog(
                Collections.singletonList(minimalTrojan("node-1", "Node 1")),
                Collections.<Subscription>emptyList(), "node-1");
        try {
            store.save(catalog);
            fail("目标为目录时 save 应抛出 IOException");
        } catch (IOException expected) {
            //预期异常
        }

        assertTrue(Files.isDirectory(target));
        assertEquals("keep", new String(Files.readAllBytes(marker), StandardCharsets.UTF_8));
        assertNoTempFiles(dir);
    }

    @Test
    public void testSnapshotListsAreImmutableAndIsolatedFromCallerLists() throws IOException {
        Path file = tempFolder.getRoot().toPath().resolve("nodes.yml");
        ProxyNode node = minimalTrojan("node-1", "Node 1");
        Subscription sub = new Subscription("sub-1", "Sub", "https://sub.example.com/x", 1L, null);
        List<ProxyNode> callerNodes = new ArrayList<>();
        callerNodes.add(node);
        List<Subscription> callerSubs = new ArrayList<>();
        callerSubs.add(sub);

        NodeStore store = new NodeStore(file);
        store.save(new NodeCatalog(callerNodes, callerSubs, node.getId()));
        callerNodes.clear();
        callerSubs.clear();

        NodeCatalog snapshot = store.snapshot();
        assertEquals(1, snapshot.getNodes().size());
        assertEquals(1, snapshot.getSubscriptions().size());
        try {
            snapshot.getNodes().add(node);
            fail("nodes 列表应不可变");
        } catch (UnsupportedOperationException expected) {
            //预期异常
        }
        try {
            snapshot.getSubscriptions().clear();
            fail("subscriptions 列表应不可变");
        } catch (UnsupportedOperationException expected) {
            //预期异常
        }
        //重载后列表同样不可变
        NodeStore reloaded = new NodeStore(file);
        reloaded.load();
        try {
            reloaded.snapshot().getNodes().add(node);
            fail("重载后的 nodes 列表应不可变");
        } catch (UnsupportedOperationException expected) {
            //预期异常
        }
    }

    @Test
    public void testSaveNeverPersistsNativeNode() throws IOException {
        Path file = tempFolder.getRoot().toPath().resolve("nodes.yml");
        ConfigProperties properties = new ConfigProperties();
        properties.setTrojanServerHost("trojan.example.com");
        properties.setTrojanServerPort(443);
        properties.setTrojanPassword("native-secret");
        ProxyNode nativeNode = NativeNode.fromConfig(properties);
        ProxyNode manual = minimalTrojan("manual-1", "Manual");

        NodeStore store = new NodeStore(file);
        store.save(new NodeCatalog(Arrays.asList(nativeNode, manual), Collections.<Subscription>emptyList(),
                NativeNode.NATIVE_ID));

        NodeCatalog snapshot = store.snapshot();
        assertEquals(1, snapshot.getNodes().size());
        assertEquals("manual-1", snapshot.getNodes().get(0).getId());
        assertEquals(NativeNode.NATIVE_ID, snapshot.getActiveNodeId());

        String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        assertFalse(raw.contains("native-secret"));
        Map<String, Object> root = parseYaml(file);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rawNodes = (List<Map<String, Object>>) root.get("nodes");
        assertEquals(1, rawNodes.size());
        assertEquals("manual-1", rawNodes.get(0).get("id"));
        assertEquals(NativeNode.NATIVE_ID, root.get("activeNodeId"));

        NodeStore reloaded = new NodeStore(file);
        reloaded.load();
        assertEquals(1, reloaded.snapshot().getNodes().size());
        assertEquals("manual-1", reloaded.snapshot().getNodes().get(0).getId());
        assertEquals(NativeNode.NATIVE_ID, reloaded.snapshot().getActiveNodeId());
    }

    @Test
    public void testNodesFileResolvesUnderDataDir() {
        Path dataDir = tempFolder.getRoot().toPath().toAbsolutePath().normalize();
        DataPaths paths = new DataPaths(new ConfigProperties(), tempFolder.getRoot().getAbsolutePath());

        assertEquals(dataDir.resolve("nodes.yml"), paths.nodesFile());
    }

    private static ProxyNode minimalTrojan(String id, String name) {
        return ProxyNode.builder()
                .id(id)
                .name(name)
                .protocol(ProtocolType.TROJAN)
                .server("trojan.example.com")
                .port(443)
                .source(NodeSource.MANUAL)
                .password("secret")
                .build();
    }

    private static Map<String, Object> parseYaml(Path file) throws IOException {
        Object loaded = new Yaml().load(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        assertTrue(loaded instanceof Map);
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) loaded;
        return root;
    }

    private static void assertNoTempFiles(Path dir) throws IOException {
        List<Path> leftovers = new ArrayList<>();
        try (java.util.stream.Stream<Path> stream = Files.list(dir)) {
            stream.forEach(path -> {
                if (path.getFileName().toString().endsWith(".tmp")) {
                    leftovers.add(path);
                }
            });
        }
        assertTrue("不应残留临时文件: " + leftovers, leftovers.isEmpty());
    }

    private static void assertNodeEquals(ProxyNode expected, ProxyNode actual) {
        assertEquals(expected.getId(), actual.getId());
        assertEquals(expected.getName(), actual.getName());
        assertEquals(expected.getProtocol(), actual.getProtocol());
        assertEquals(expected.getServer(), actual.getServer());
        assertEquals(expected.getPort(), actual.getPort());
        assertEquals(expected.getSource(), actual.getSource());
        assertEquals(expected.getSubscriptionId(), actual.getSubscriptionId());
        assertEquals(expected.getSourceKey(), actual.getSourceKey());
        assertEquals(expected.getPassword(), actual.getPassword());
        assertEquals(expected.getUuid(), actual.getUuid());
        assertEquals(expected.getFlow(), actual.getFlow());
        assertEquals(expected.getTransport(), actual.getTransport());
        assertEquals(expected.getSecurity(), actual.getSecurity());
        assertEquals(expected.getSni(), actual.getSni());
        assertEquals(expected.getFingerprint(), actual.getFingerprint());
        assertEquals(expected.getPublicKey(), actual.getPublicKey());
        assertEquals(expected.getShortId(), actual.getShortId());
        assertEquals(expected.isAllowInsecure(), actual.isAllowInsecure());
        assertEquals(expected.getWsPath(), actual.getWsPath());
        assertEquals(expected.getWsHost(), actual.getWsHost());
        assertEquals(expected.getObfsType(), actual.getObfsType());
        assertEquals(expected.getObfsPassword(), actual.getObfsPassword());
        assertEquals(expected.getUpMbps(), actual.getUpMbps());
        assertEquals(expected.getDownMbps(), actual.getDownMbps());
        assertEquals(expected.getPortHopping(), actual.getPortHopping());
        assertEquals(expected.getPinSha256(), actual.getPinSha256());
        assertEquals(expected.getAlpn(), actual.getAlpn());
    }

    private static void assertSubscriptionEquals(Subscription expected, Subscription actual) {
        assertEquals(expected.getId(), actual.getId());
        assertEquals(expected.getName(), actual.getName());
        assertEquals(expected.getUrl(), actual.getUrl());
        assertEquals(expected.getUpdatedAt(), actual.getUpdatedAt());
        assertEquals(expected.getLastError(), actual.getLastError());
    }
}
