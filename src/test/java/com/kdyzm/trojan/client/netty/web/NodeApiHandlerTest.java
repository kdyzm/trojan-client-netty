package com.kdyzm.trojan.client.netty.web;

import com.kdyzm.trojan.client.netty.geo.GeoDownloadSettingsStore;
import com.kdyzm.trojan.client.netty.monitor.JvmMetricsCollector;
import com.kdyzm.trojan.client.netty.monitor.NodeApiExecutor;
import com.kdyzm.trojan.client.netty.monitor.TrafficMonitor;
import com.kdyzm.trojan.client.netty.outbound.OutboundManager;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.properties.DataPaths;
import com.kdyzm.trojan.client.netty.proxy.NodeCatalog;
import com.kdyzm.trojan.client.netty.proxy.NodeService;
import com.kdyzm.trojan.client.netty.proxy.NodeStore;
import com.kdyzm.trojan.client.netty.proxy.ProtocolType;
import com.kdyzm.trojan.client.netty.proxy.ProxyCodecRegistry;
import com.kdyzm.trojan.client.netty.proxy.ProxyNode;
import com.kdyzm.trojan.client.netty.proxy.ParsedSubscription;
import com.kdyzm.trojan.client.netty.proxy.Subscription;
import com.kdyzm.trojan.client.netty.proxy.SubscriptionFetcher;
import com.kdyzm.trojan.client.netty.proxy.SubscriptionParser;
import com.kdyzm.trojan.client.netty.proxy.SubscriptionService;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.rules.ConfigExecutor;
import com.kdyzm.trojan.client.netty.rules.RoutingRegistry;
import com.kdyzm.trojan.client.netty.rules.RulesStore;
import com.kdyzm.trojan.client.netty.singbox.CoreSettingsStore;
import com.kdyzm.trojan.client.netty.singbox.CoreStatus;
import com.kdyzm.trojan.client.netty.singbox.SingBoxBinaryManager;
import com.kdyzm.trojan.client.netty.singbox.SingBoxInstance;
import com.kdyzm.trojan.client.netty.singbox.SingBoxRuntime;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.CharsetUtil;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 节点管理 API（/api/nodes*）与 AdminHttpHandler 节点路由测试。
 */
public class NodeApiHandlerTest {

    private static final String REALITY_PUBLIC_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY";

    private static final String VLESS_REALITY_LINK =
            "vless://11111111-2222-3333-4444-555555555555@jp.example.com:443"
                    + "?encryption=none&security=reality&sni=www.microsoft.com&fp=chrome"
                    + "&pbk=" + REALITY_PUBLIC_KEY + "&sid=1234&type=tcp&flow=xtls-rprx-vision"
                    + "#JP%20Reality";

    private static final String VLESS_WS_LINK =
            "vless://66666666-7777-8888-9999-000000000000@ws.example.com:8443"
                    + "?security=tls&type=ws&sni=ws.example.com&path=%2Fws&host=cdn.example.com&alpn=h2"
                    + "#JP%20WS";

    private static final String HY2_LINK =
            "hysteria2://hy2pass@hy.example.com:35000"
                    + "?sni=hy.example.com&insecure=1&mport=35000-39000"
                    + "&obfs=salamander&obfs-password=obfs-secret&up=100&down=50&alpn=h3"
                    + "#JP%20Hy2";

    private static final String SS_LINK = "ss://YWVzLTEyOC1nY206cGFzc3dvcmQ@host:8388#SS";

    private static final String SUB_URL = "https://sub.example.com/link?token=secret-token-1234567890";

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private Path dataDir;
    private ConfigProperties properties;
    private NodeStore store;
    private FakeRuntime runtime;
    private OutboundManager outboundManager;
    private NodeService nodeService;
    private FakeFetcher fetcher;
    private SubscriptionService subscriptionService;
    private CoreSettingsStore coreSettingsStore;
    private FakeBinaryManager binaryManager;
    private NodeApiExecutor executor;
    private NodeApiHandler nodeApiHandler;
    private AdminHttpHandler admin;
    private ConfigExecutor configExecutor;
    private RulesStore rulesStore;
    private RoutingRegistry registry;

    @Before
    public void setUp() throws Exception {
        dataDir = tempFolder.newFolder("data").toPath();
        properties = new ConfigProperties();
        properties.setTrojanServerHost("trojan.example.com");
        properties.setTrojanServerPort(443);
        properties.setTrojanPassword("s3cr3t-password");
        properties.setSocks5Port(18008);
        properties.setHttpPort(18009);
        properties.setMonitorHost("127.0.0.1");
        properties.setMonitorPort(18010);

        store = new NodeStore(dataDir.resolve("nodes.yml"));
        store.load();
        runtime = new FakeRuntime();
        outboundManager = new OutboundManager(properties, store, runtime);
        nodeService = new NodeService(store, outboundManager, properties);
        fetcher = new FakeFetcher();
        subscriptionService = new SubscriptionService(store, nodeService, fetcher,
                new SubscriptionParser(new ProxyCodecRegistry()));
        coreSettingsStore = new CoreSettingsStore(dataDir.resolve("core-settings.yml"));
        binaryManager = new FakeBinaryManager(new DataPaths(properties, dataDir.toString()),
                coreSettingsStore);
        executor = new NodeApiExecutor();
        nodeApiHandler = new NodeApiHandler(nodeService, subscriptionService, outboundManager,
                binaryManager, coreSettingsStore, executor);

        registry = new RoutingRegistry();
        rulesStore = new RulesStore(dataDir.resolve("rules.yml").toFile(),
                dataDir.resolve("none.txt").toFile(), RoutingSettings.defaults(), registry);
        rulesStore.initialize();
        configExecutor = new ConfigExecutor();
        admin = new AdminHttpHandler(new TrafficMonitor(), new JvmMetricsCollector(), Runnable::run,
                rulesStore, null, configExecutor, registry, nodeApiHandler);
    }

    @After
    public void tearDown() {
        if (executor != null) {
            executor.close();
        }
        if (configExecutor != null) {
            configExecutor.destroy();
        }
    }

    // ------------------------------------------------------------ catalog

    @Test
    public void testGetNodesReturnsCatalogWithNativeMaskedSubscriptionAndCore() throws Exception {
        ProxyNode node = ProxyNode.builder()
                .id("n1").name("JP Reality").protocol(ProtocolType.VLESS)
                .server("jp.example.com").port(443)
                .source(com.kdyzm.trojan.client.netty.proxy.NodeSource.SUBSCRIPTION)
                .subscriptionId("sub-1").sourceKey("sha256:abc")
                .uuid("11111111-2222-3333-4444-555555555555")
                .flow("xtls-rprx-vision").transport("tcp").security("reality")
                .sni("www.microsoft.com").fingerprint("chrome")
                .publicKey(REALITY_PUBLIC_KEY).shortId("1234")
                .alpn("h2,http/1.1").allowInsecure(false)
                .build();
        Subscription subscription = new Subscription("sub-1", "订阅 A", SUB_URL, 123456L, null);
        seed(Collections.singletonList(node), Collections.singletonList(subscription), "n1");

        FullHttpResponse response = send(get("/api/nodes"));
        assertEquals(HttpResponseStatus.OK, response.status());
        assertEquals("application/json; charset=UTF-8",
                response.headers().get(HttpHeaderNames.CONTENT_TYPE));
        String raw = body(response);
        assertFalse("响应不能泄露原生密码", raw.contains("s3cr3t-password"));
        assertFalse("响应不能泄露完整订阅 token", raw.contains("secret-token-1234567890"));

        Map<String, Object> root = json(raw);
        assertEquals("n1", root.get("activeNodeId"));
        List<Map<String, Object>> nodes = list(root.get("nodes"));
        assertEquals(2, nodes.size());

        Map<String, Object> nativeNode = nodes.get(0);
        assertEquals("native-trojan", nativeNode.get("id"));
        assertEquals("原生 Trojan", nativeNode.get("name"));
        assertEquals("TROJAN", nativeNode.get("protocol"));
        assertEquals(Boolean.TRUE, nativeNode.get("native"));
        assertEquals("NATIVE", nativeNode.get("source"));
        assertEquals("trojan.example.com", nativeNode.get("server"));
        assertEquals(443, ((Number) nativeNode.get("port")).intValue());
        assertEquals(Boolean.TRUE, nativeNode.get("passwordConfigured"));
        assertEquals("TLS", nativeNode.get("summary"));
        assertFalse("原生节点不能返回 password 字段", nativeNode.containsKey("password"));

        Map<String, Object> vless = nodes.get(1);
        assertEquals("n1", vless.get("id"));
        assertEquals("JP Reality", vless.get("name"));
        assertEquals("VLESS", vless.get("protocol"));
        assertEquals(Boolean.FALSE, vless.get("native"));
        assertEquals("SUBSCRIPTION", vless.get("source"));
        assertEquals("sub-1", vless.get("subscriptionId"));
        assertEquals("订阅 A", vless.get("subscriptionName"));
        assertEquals("jp.example.com", vless.get("server"));
        assertEquals(443, ((Number) vless.get("port")).intValue());
        assertEquals("Reality · Vision", vless.get("summary"));
        Map<String, Object> fields = map(vless.get("fields"));
        assertEquals("11111111-2222-3333-4444-555555555555", fields.get("uuid"));
        assertEquals("xtls-rprx-vision", fields.get("flow"));
        assertEquals("tcp", fields.get("transport"));
        assertEquals("reality", fields.get("security"));
        assertEquals("www.microsoft.com", fields.get("sni"));
        assertEquals("chrome", fields.get("fingerprint"));
        assertEquals(REALITY_PUBLIC_KEY, fields.get("publicKey"));
        assertEquals("1234", fields.get("shortId"));
        assertEquals("h2,http/1.1", fields.get("alpn"));
        assertEquals(Boolean.FALSE, fields.get("allowInsecure"));

        List<Map<String, Object>> subscriptions = list(root.get("subscriptions"));
        assertEquals(1, subscriptions.size());
        Map<String, Object> sub = subscriptions.get(0);
        assertEquals("sub-1", sub.get("id"));
        assertEquals("订阅 A", sub.get("name"));
        assertEquals(1, ((Number) sub.get("nodeCount")).intValue());
        assertEquals(123456L, ((Number) sub.get("updatedAt")).longValue());
        String maskedUrl = String.valueOf(sub.get("maskedUrl"));
        assertTrue(maskedUrl.contains("https://sub.example.com"));
        assertTrue(maskedUrl.contains("***"));
        assertFalse(maskedUrl.contains("secret-token"));
        assertFalse("响应不能返回 url 原文", sub.containsKey("url"));
        assertTrue(sub.containsKey("lastError"));

        Map<String, Object> core = map(root.get("core"));
        assertEquals("STOPPED", core.get("state"));
        assertEquals("windows-amd64", core.get("platform"));
        assertTrue(core.containsKey("binaryPath"));
        assertTrue(core.containsKey("version"));
        assertTrue(core.containsKey("error"));
        assertTrue(core.containsKey("localPort"));
    }

    @Test
    public void testMaskUrlKeepsSchemeHostAndEdges() {
        assertEquals("***", NodeJsonWriter.maskUrl(null));
        assertEquals("***", NodeJsonWriter.maskUrl("short"));
        assertEquals("https://sub.example.com***", NodeJsonWriter.maskUrl("https://sub.example.com/a"));
        assertEquals("https://sub.example.com/link?***7890", NodeJsonWriter.maskUrl(SUB_URL));
        assertEquals("https://sub.example.com***",
                NodeJsonWriter.maskUrl("https://user:pass@sub.example.com/x"));
        assertEquals("https://sub.example.com***",
                NodeJsonWriter.maskUrl("https://sub.example.com/123456789"));
        assertEquals("https://sub.example.com/12345***8901",
                NodeJsonWriter.maskUrl("https://sub.example.com/12345678901"));
        assertEquals("abcdef***wxyz", NodeJsonWriter.maskUrl("abcdef123456wxyz"));
    }

    @Test
    public void testCatalogSummariesIncludeVlessWsAndHysteria2Variants() throws Exception {
        ProxyNode ws = ProxyNode.builder()
                .id("ws").name("WS").protocol(ProtocolType.VLESS)
                .server("ws.example.com").port(8443).uuid("uuid-ws")
                .transport("ws").security("tls").alpn("h2,http/1.1")
                .allowInsecure(true).build();
        ProxyNode hy2 = ProxyNode.builder()
                .id("hy2").name("Hy2").protocol(ProtocolType.HYSTERIA2)
                .server("hy.example.com").port(443).password("pass")
                .portHopping("35000-39000").obfsType("salamander").obfsPassword("obfs")
                .upMbps(100).downMbps(50).build();
        ProxyNode trojan = ProxyNode.builder()
                .id("tj").name("Trojan").protocol(ProtocolType.TROJAN)
                .server("t.example.com").port(443).password("pass").build();
        seed(Arrays.asList(ws, hy2, trojan), Collections.<Subscription>emptyList(), "native-trojan");

        Map<String, Object> root = json(body(send(get("/api/nodes"))));
        List<Map<String, Object>> nodes = list(root.get("nodes"));
        Map<String, Object> wsNode = nodes.get(1);
        assertEquals("TLS · WS", wsNode.get("summary"));
        assertEquals("h2,http/1.1", map(wsNode.get("fields")).get("alpn"));
        assertEquals(Boolean.TRUE, map(wsNode.get("fields")).get("allowInsecure"));

        Map<String, Object> hy2Node = nodes.get(2);
        assertEquals("QUIC · 端口跳跃 · obfs", hy2Node.get("summary"));
        Map<String, Object> hy2Fields = map(hy2Node.get("fields"));
        assertEquals("pass", hy2Fields.get("password"));
        assertEquals("salamander", hy2Fields.get("obfsType"));
        assertEquals("obfs", hy2Fields.get("obfsPassword"));
        assertEquals(100, ((Number) hy2Fields.get("upMbps")).intValue());
        assertEquals(50, ((Number) hy2Fields.get("downMbps")).intValue());
        assertEquals("35000-39000", hy2Fields.get("portHopping"));

        Map<String, Object> trojanNode = nodes.get(3);
        assertEquals("TLS", trojanNode.get("summary"));
        assertEquals("pass", map(trojanNode.get("fields")).get("password"));
        assertEquals(Boolean.FALSE, trojanNode.get("native"));
    }

    // ------------------------------------------------------------ create/update

    @Test
    public void testCreateNodeReturnsCatalogAndInvalidNodeReturns400() throws Exception {
        String createBody = "{"
                + "\"name\":\"新建 VLESS\","
                + "\"protocol\":\"VLESS\","
                + "\"server\":\"new.example.com\","
                + "\"port\":443,"
                + "\"fields\":{"
                + "\"uuid\":\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\","
                + "\"flow\":\"xtls-rprx-vision\","
                + "\"transport\":\"tcp\","
                + "\"security\":\"reality\","
                + "\"sni\":\"www.example.com\","
                + "\"publicKey\":\"" + REALITY_PUBLIC_KEY + "\","
                + "\"shortId\":\"abcd\","
                + "\"allowInsecure\":false,"
                + "\"alpn\":\"h2\""
                + "}}";
        FullHttpResponse created = send(write(HttpMethod.POST, "/api/nodes", createBody));
        assertEquals(HttpResponseStatus.OK, created.status());
        assertEquals("application/json; charset=UTF-8",
                created.headers().get(HttpHeaderNames.CONTENT_TYPE));
        String raw = body(created);
        assertFalse("新增节点响应不能包含原生密码", raw.contains("s3cr3t-password"));
        Map<String, Object> catalog = json(raw);
        assertEquals("native-trojan", catalog.get("activeNodeId"));
        List<Map<String, Object>> nodes = list(catalog.get("nodes"));
        assertEquals(2, nodes.size());
        Map<String, Object> createdNode = null;
        for (Map<String, Object> candidate : nodes) {
            if (!"native-trojan".equals(candidate.get("id"))) {
                createdNode = candidate;
            }
        }
        assertNotNull(createdNode);
        assertEquals("新建 VLESS", createdNode.get("name"));
        assertEquals("VLESS", createdNode.get("protocol"));
        assertEquals(Boolean.FALSE, createdNode.get("native"));
        assertEquals("MANUAL", createdNode.get("source"));
        assertEquals("Reality · Vision", createdNode.get("summary"));
        Map<String, Object> fields = map(createdNode.get("fields"));
        assertEquals("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", fields.get("uuid"));
        assertEquals("h2", fields.get("alpn"));
        assertEquals(1, store.snapshot().getNodes().size());
        assertEquals("新建 VLESS", store.snapshot().getNodes().get(0).getName());

        String invalidBody = "{\"name\":\"坏节点\",\"protocol\":\"VLESS\",\"server\":\"bad.example.com\","
                + "\"port\":443,\"fields\":{\"security\":\"tls\"}}";
        FullHttpResponse invalid = send(write(HttpMethod.POST, "/api/nodes", invalidBody));
        assertEquals(HttpResponseStatus.BAD_REQUEST, invalid.status());
        assertEquals("application/json; charset=UTF-8",
                invalid.headers().get(HttpHeaderNames.CONTENT_TYPE));
        Map<String, Object> invalidJson = json(body(invalid));
        String error = String.valueOf(invalidJson.get("error"));
        assertTrue(error.contains("uuid"));
        assertEquals("非法节点不应落盘", 1, store.snapshot().getNodes().size());

        FullHttpResponse malformed = send(write(HttpMethod.POST, "/api/nodes", "{not-valid-json"));
        assertEquals(HttpResponseStatus.BAD_REQUEST, malformed.status());
        assertTrue("非法 JSON 应返回 JSON error", body(malformed).contains("\"error\""));
        assertEquals(1, store.snapshot().getNodes().size());
    }

    @Test
    public void testCreateAndUpdateInvalidPinAndFlowReturn400() throws Exception {
        String badPinBody = "{"
                + "\"name\":\"坏 Hysteria2\","
                + "\"protocol\":\"HYSTERIA2\","
                + "\"server\":\"hy.example.com\","
                + "\"port\":443,"
                + "\"password\":\"secret\","
                + "\"pinSha256\":\"not-64-hex\""
                + "}";
        FullHttpResponse badPin = send(write(HttpMethod.POST, "/api/nodes", badPinBody));
        assertEquals(HttpResponseStatus.BAD_REQUEST, badPin.status());
        assertTrue(String.valueOf(json(body(badPin)).get("error")).contains("pinSHA256"));
        assertTrue("非法 pin 不应落盘", store.snapshot().getNodes().isEmpty());

        String badFlowBody = "{"
                + "\"name\":\"坏 VLESS\","
                + "\"protocol\":\"VLESS\","
                + "\"server\":\"v.example.com\","
                + "\"port\":443,"
                + "\"uuid\":\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\","
                + "\"security\":\"none\","
                + "\"flow\":\"xtls-rprx-vision\""
                + "}";
        FullHttpResponse badFlow = send(write(HttpMethod.POST, "/api/nodes", badFlowBody));
        assertEquals(HttpResponseStatus.BAD_REQUEST, badFlow.status());
        String flowError = String.valueOf(json(body(badFlow)).get("error"));
        assertTrue(flowError.contains("flow"));
        assertTrue(flowError.contains("security"));
        assertTrue("非法 flow 不应落盘", store.snapshot().getNodes().isEmpty());

        seed(Collections.singletonList(vless("n1", "旧节点")), Collections.<Subscription>emptyList(),
                "native-trojan");
        String badUpdateBody = "{"
                + "\"name\":\"更新坏 flow\","
                + "\"protocol\":\"VLESS\","
                + "\"server\":\"jp.example.com\","
                + "\"port\":443,"
                + "\"uuid\":\"11111111-2222-3333-4444-555555555555\","
                + "\"security\":\"none\","
                + "\"flow\":\"xtls-rprx-vision\""
                + "}";
        FullHttpResponse badUpdate = send(write(HttpMethod.PUT, "/api/nodes/n1", badUpdateBody));
        assertEquals(HttpResponseStatus.BAD_REQUEST, badUpdate.status());
        assertTrue(String.valueOf(json(body(badUpdate)).get("error")).contains("flow"));
        ProxyNode stored = store.snapshot().getNodes().get(0);
        assertEquals("旧节点", stored.getName());
        assertEquals("reality", stored.getSecurity());
        assertEquals("xtls-rprx-vision", stored.getFlow());
    }

    @Test
    public void testUpdateNodeSupportsFlatFieldsAndRejectsNative() throws Exception {
        seed(Collections.singletonList(vless("n1", "旧名称")), Collections.<Subscription>emptyList(),
                "native-trojan");
        String updateBody = "{\"name\":\"新名称\",\"protocol\":\"VLESS\",\"server\":\"jp2.example.com\","
                + "\"port\":8443,\"uuid\":\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\","
                + "\"transport\":\"ws\",\"security\":\"tls\",\"sni\":\"ws.example.com\","
                + "\"wsPath\":\"/ws\",\"wsHost\":\"cdn.example.com\",\"allowInsecure\":true,\"alpn\":\"h2\"}";
        FullHttpResponse updated = send(write(HttpMethod.PUT, "/api/nodes/n1", updateBody));
        assertEquals(HttpResponseStatus.OK, updated.status());
        Map<String, Object> catalog = json(body(updated));
        List<Map<String, Object>> nodes = list(catalog.get("nodes"));
        Map<String, Object> node = nodes.get(1);
        assertEquals("n1", node.get("id"));
        assertEquals("新名称", node.get("name"));
        assertEquals("TLS · WS", node.get("summary"));
        assertEquals("jp2.example.com", node.get("server"));
        assertEquals(8443, ((Number) node.get("port")).intValue());
        Map<String, Object> fields = map(node.get("fields"));
        assertEquals("/ws", fields.get("wsPath"));
        assertEquals("cdn.example.com", fields.get("wsHost"));
        assertEquals(Boolean.TRUE, fields.get("allowInsecure"));
        assertEquals("h2", fields.get("alpn"));

        String nativeUpdateBody = "{\"name\":\"hack\",\"protocol\":\"TROJAN\",\"server\":\"evil.com\","
                + "\"port\":443,\"password\":\"x\"}";
        FullHttpResponse nativeUpdate = send(write(HttpMethod.PUT, "/api/nodes/native-trojan",
                nativeUpdateBody));
        assertEquals(HttpResponseStatus.BAD_REQUEST, nativeUpdate.status());
        assertTrue(String.valueOf(json(body(nativeUpdate)).get("error")).contains("原生"));
    }

    // ------------------------------------------------------------ native protection / delete

    @Test
    public void testNativeNodeCannotBeDeletedAndActiveNodeDeleteReturns409() throws Exception {
        FullHttpResponse deleteNative = send(write(HttpMethod.DELETE, "/api/nodes/native-trojan", ""));
        assertEquals(HttpResponseStatus.BAD_REQUEST, deleteNative.status());
        assertEquals("application/json; charset=UTF-8",
                deleteNative.headers().get(HttpHeaderNames.CONTENT_TYPE));
        assertTrue(String.valueOf(json(body(deleteNative)).get("error")).contains("原生"));

        seed(Collections.singletonList(vless("n1", "当前节点")), Collections.<Subscription>emptyList(),
                "n1");
        FullHttpResponse deleteActive = send(write(HttpMethod.DELETE, "/api/nodes/n1", ""));
        assertEquals(HttpResponseStatus.CONFLICT, deleteActive.status());
        assertTrue(String.valueOf(json(body(deleteActive)).get("error")).contains("请先切换当前节点"));
        assertEquals(1, store.snapshot().getNodes().size());
        assertEquals("n1", store.snapshot().getActiveNodeId());

        FullHttpResponse switched = send(write(HttpMethod.POST, "/api/nodes/active",
                "{\"id\":\"native-trojan\"}"));
        assertEquals(HttpResponseStatus.OK, switched.status());
        assertEquals("native-trojan", json(body(switched)).get("activeNodeId"));
        assertEquals("native-trojan", store.snapshot().getActiveNodeId());

        FullHttpResponse deleted = send(write(HttpMethod.DELETE, "/api/nodes/n1", ""));
        assertEquals(HttpResponseStatus.OK, deleted.status());
        assertEquals(Boolean.TRUE, json(body(deleted)).get("ok"));
        assertTrue(store.snapshot().getNodes().isEmpty());
    }

    // ------------------------------------------------------------ active switching

    @Test
    public void testSwitchActiveSuccessUpdatesStoreAndFailureKeepsActive() throws Exception {
        seed(Arrays.asList(vless("n1", "节点一"), vless("n2", "节点二")),
                Collections.<Subscription>emptyList(), "native-trojan");

        FullHttpResponse success = send(write(HttpMethod.POST, "/api/nodes/active", "{\"id\":\"n1\"}"));
        assertEquals(HttpResponseStatus.OK, success.status());
        Map<String, Object> successJson = json(body(success));
        assertEquals("n1", successJson.get("activeNodeId"));
        Map<String, Object> core = map(successJson.get("core"));
        assertEquals("RUNNING", core.get("state"));
        assertEquals(19001, ((Number) core.get("localPort")).intValue());
        assertEquals("n1", store.snapshot().getActiveNodeId());
        assertEquals(1, runtime.launchCalls);

        runtime.launchFailure = new IOException("sing-box 内核不可用，测试失败");
        FullHttpResponse failure = send(write(HttpMethod.POST, "/api/nodes/active", "{\"id\":\"n2\"}"));
        assertEquals(HttpResponseStatus.BAD_GATEWAY, failure.status());
        assertEquals("application/json; charset=UTF-8",
                failure.headers().get(HttpHeaderNames.CONTENT_TYPE));
        String error = String.valueOf(json(body(failure)).get("error"));
        assertTrue(error.contains("sing-box 内核不可用"));
        assertEquals("切换失败后 active 应保持不变", "n1", store.snapshot().getActiveNodeId());
        assertEquals("切换失败后 store 节点不变", 2, store.snapshot().getNodes().size());

        FullHttpResponse missingId = send(write(HttpMethod.POST, "/api/nodes/active", "{}"));
        assertEquals(HttpResponseStatus.BAD_REQUEST, missingId.status());
        assertTrue(body(missingId).contains("\"error\""));

        FullHttpResponse unknownId = send(write(HttpMethod.POST, "/api/nodes/active",
                "{\"id\":\"not-exist\"}"));
        assertEquals(HttpResponseStatus.BAD_REQUEST, unknownId.status());
        assertEquals("n1", store.snapshot().getActiveNodeId());
    }

    // ------------------------------------------------------------ subscriptions

    @Test
    public void testSubscriptionPreviewImportRefreshAndDelete() throws Exception {
        String initialContent = VLESS_REALITY_LINK + "\n" + HY2_LINK + "\n" + SS_LINK;
        fetcher.contents.put(SUB_URL, initialContent);

        FullHttpResponse preview = send(write(HttpMethod.POST, "/api/nodes/subscriptions/preview",
                "{\"url\":\"" + SUB_URL + "\"}"));
        assertEquals(HttpResponseStatus.OK, preview.status());
        String previewRaw = body(preview);
        assertFalse("预览响应不能回显订阅 URL", previewRaw.contains("secret-token-1234567890"));
        Map<String, Object> previewJson = json(previewRaw);
        assertEquals(3, ((Number) previewJson.get("total")).intValue());
        assertEquals(2, ((Number) previewJson.get("supported")).intValue());
        List<Map<String, Object>> groups = list(previewJson.get("groups"));
        assertEquals(2, groups.size());
        assertEquals("VLESS", groups.get(0).get("protocol"));
        assertEquals("Reality/TCP", groups.get(0).get("detail"));
        assertEquals(1, ((Number) groups.get(0).get("count")).intValue());
        assertEquals("HYSTERIA2", groups.get(1).get("protocol"));
        assertEquals("QUIC", groups.get(1).get("detail"));
        List<Map<String, Object>> previewNodes = list(previewJson.get("nodes"));
        assertEquals(2, previewNodes.size());
        assertEquals("JP Reality", previewNodes.get(0).get("name"));
        assertEquals("VLESS", previewNodes.get(0).get("protocol"));
        assertEquals("jp.example.com", previewNodes.get(0).get("server"));
        assertEquals("Reality · Vision", previewNodes.get(0).get("summary"));
        assertNotNull(previewNodes.get(0).get("key"));
        List<Map<String, Object>> unsupported = list(previewJson.get("unsupported"));
        assertEquals(1, unsupported.size());
        assertEquals("ss", unsupported.get(0).get("scheme"));
        assertEquals(3, ((Number) unsupported.get(0).get("lineNumber")).intValue());
        assertTrue(String.valueOf(unsupported.get(0).get("reason")).length() > 0);

        FullHttpResponse badPreview = send(write(HttpMethod.POST, "/api/nodes/subscriptions/preview",
                "{\"url\":\"\"}"));
        assertEquals(HttpResponseStatus.BAD_REQUEST, badPreview.status());
        assertTrue(body(badPreview).contains("\"error\""));

        fetcher.failure = new IOException("下载失败，HTTP 状态码: 500");
        FullHttpResponse failedPreview = send(write(HttpMethod.POST,
                "/api/nodes/subscriptions/preview", "{\"url\":\"" + SUB_URL + "\"}"));
        assertEquals(HttpResponseStatus.BAD_GATEWAY, failedPreview.status());
        assertTrue(String.valueOf(json(body(failedPreview)).get("error")).contains("下载失败"));
        fetcher.failure = null;

        ParsedSubscription parsed = new SubscriptionParser(new ProxyCodecRegistry()).parse(initialContent);
        String key1 = parsed.getNodes().get(0).getSourceKey();
        String key2 = parsed.getNodes().get(1).getSourceKey();
        String importBody = "{\"name\":\"测试订阅\",\"url\":\"" + SUB_URL + "\",\"nodeKeys\":[\""
                + key1 + "\",\"" + key2 + "\"],\"replaceExisting\":false}";
        FullHttpResponse imported = send(write(HttpMethod.POST, "/api/nodes/subscriptions", importBody));
        assertEquals(HttpResponseStatus.OK, imported.status());
        Map<String, Object> importJson = json(body(imported));
        assertEquals(2, ((Number) importJson.get("importedCount")).intValue());
        String subscriptionId = String.valueOf(importJson.get("subscriptionId"));
        assertNotNull(subscriptionId);
        assertFalse(subscriptionId.isEmpty());
        assertEquals(2, store.snapshot().getNodes().size());
        assertEquals(1, store.snapshot().getSubscriptions().size());
        assertEquals(SUB_URL, store.snapshot().getSubscriptions().get(0).getUrl());

        FullHttpResponse afterImport = send(get("/api/nodes"));
        String afterImportRaw = body(afterImport);
        assertFalse(afterImportRaw.contains("secret-token-1234567890"));
        Map<String, Object> catalog = json(afterImportRaw);
        Map<String, Object> sub = list(catalog.get("subscriptions")).get(0);
        assertEquals(2, ((Number) sub.get("nodeCount")).intValue());
        assertFalse(String.valueOf(sub.get("maskedUrl")).contains("secret-token"));

        String activeNodeId = store.snapshot().getNodes().get(0).getId();
        FullHttpResponse activate = send(write(HttpMethod.POST, "/api/nodes/active",
                "{\"id\":\"" + activeNodeId + "\"}"));
        assertEquals(HttpResponseStatus.OK, activate.status());
        assertEquals(activeNodeId, store.snapshot().getActiveNodeId());

        String refreshedContent = VLESS_REALITY_LINK.replace("#JP%20Reality", "#JP%20Reality%20V2")
                + "\n" + VLESS_WS_LINK;
        fetcher.contents.put(SUB_URL, refreshedContent);
        FullHttpResponse refresh = send(write(HttpMethod.POST,
                "/api/nodes/subscriptions/" + subscriptionId + "/refresh", ""));
        assertEquals(HttpResponseStatus.OK, refresh.status());
        Map<String, Object> refreshJson = json(body(refresh));
        assertEquals(1, ((Number) refreshJson.get("added")).intValue());
        assertEquals(1, ((Number) refreshJson.get("updated")).intValue());
        assertEquals(1, ((Number) refreshJson.get("removed")).intValue());
        assertEquals(Boolean.FALSE, refreshJson.get("activeFallback"));
        assertEquals(2, store.snapshot().getNodes().size());
        assertEquals(SUB_URL, store.snapshot().getSubscriptions().get(0).getUrl());

        fetcher.contents.put(SUB_URL, VLESS_WS_LINK);
        FullHttpResponse fallbackRefresh = send(write(HttpMethod.POST,
                "/api/nodes/subscriptions/" + subscriptionId + "/refresh", ""));
        assertEquals(HttpResponseStatus.OK, fallbackRefresh.status());
        Map<String, Object> fallbackJson = json(body(fallbackRefresh));
        assertEquals(Boolean.TRUE, fallbackJson.get("activeFallback"));
        assertEquals(0, ((Number) fallbackJson.get("added")).intValue());
        assertEquals(1, ((Number) fallbackJson.get("updated")).intValue());
        assertEquals(1, ((Number) fallbackJson.get("removed")).intValue());
        assertEquals("native-trojan", store.snapshot().getActiveNodeId());
        assertTrue("回退原生后应停止内核", runtime.stopCalls >= 1);

        FullHttpResponse deleteUnknown = send(write(HttpMethod.DELETE,
                "/api/nodes/subscriptions/not-exist", ""));
        assertEquals(HttpResponseStatus.BAD_REQUEST, deleteUnknown.status());
        assertTrue(body(deleteUnknown).contains("\"error\""));

        FullHttpResponse deleted = send(write(HttpMethod.DELETE,
                "/api/nodes/subscriptions/" + subscriptionId, ""));
        assertEquals(HttpResponseStatus.OK, deleted.status());
        assertEquals(Boolean.TRUE, json(body(deleted)).get("ok"));
        assertTrue(store.snapshot().getNodes().isEmpty());
        assertTrue(store.snapshot().getSubscriptions().isEmpty());
    }

    // ------------------------------------------------------------ security

    @Test
    public void testWriteRequestsRequireAdminHeaderAndOriginCheck() throws Exception {
        String createBody = "{\"name\":\"无头请求\",\"protocol\":\"TROJAN\",\"server\":\"t.example.com\","
                + "\"port\":443,\"password\":\"pass\"}";
        FullHttpResponse noHeaderPost = send(write(HttpMethod.POST, "/api/nodes", createBody, false));
        assertEquals(HttpResponseStatus.FORBIDDEN, noHeaderPost.status());
        noHeaderPost.release();

        FullHttpResponse noHeaderPut = send(write(HttpMethod.PUT, "/api/nodes/n1", createBody, false));
        assertEquals(HttpResponseStatus.FORBIDDEN, noHeaderPut.status());
        noHeaderPut.release();

        FullHttpResponse noHeaderDelete = send(write(HttpMethod.DELETE, "/api/nodes/n1", "", false));
        assertEquals(HttpResponseStatus.FORBIDDEN, noHeaderDelete.status());
        noHeaderDelete.release();

        FullHttpResponse noHeaderActive = send(write(HttpMethod.POST, "/api/nodes/active",
                "{\"id\":\"native-trojan\"}", false));
        assertEquals(HttpResponseStatus.FORBIDDEN, noHeaderActive.status());
        noHeaderActive.release();

        FullHttpResponse noHeaderRefresh = send(write(HttpMethod.POST,
                "/api/nodes/subscriptions/sub-1/refresh", "", false));
        assertEquals(HttpResponseStatus.FORBIDDEN, noHeaderRefresh.status());
        noHeaderRefresh.release();

        FullHttpResponse noHeaderInstall = send(write(HttpMethod.POST,
                "/api/nodes/core/install", "{\"mode\":\"path\",\"path\":\"x\"}", false));
        assertEquals(HttpResponseStatus.FORBIDDEN, noHeaderInstall.status());
        noHeaderInstall.release();
        assertEquals("被拒绝的内核设置请求不能写入文件", null, coreSettingsStore.binaryPath());

        DefaultFullHttpRequest crossOrigin = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1,
                HttpMethod.POST, "/api/nodes",
                Unpooled.copiedBuffer(createBody, CharsetUtil.UTF_8));
        crossOrigin.headers().set("Host", "127.0.0.1:10810");
        crossOrigin.headers().set("X-Routing-Admin", "1");
        crossOrigin.headers().set("Origin", "http://attacker.example");
        FullHttpResponse crossOriginResponse = send(crossOrigin);
        assertEquals(HttpResponseStatus.FORBIDDEN, crossOriginResponse.status());
        crossOriginResponse.release();
        assertTrue("被拒绝的写请求不能落盘", store.snapshot().getNodes().isEmpty());

        FullHttpResponse badHost = send(withHost(get("/api/nodes"), "attacker.example:10810"));
        assertEquals(HttpResponseStatus.FORBIDDEN, badHost.status());
        badHost.release();

        FullHttpResponse sameOrigin = send(write(HttpMethod.POST, "/api/nodes", createBody));
        assertEquals(HttpResponseStatus.OK, sameOrigin.status());
        sameOrigin.release();
        assertEquals("同源写请求应落盘", 1, store.snapshot().getNodes().size());
    }

    // ------------------------------------------------------------ core

    @Test
    public void testCoreStatusInstallPathDownloadRetryAndErrors() throws Exception {
        FullHttpResponse initial = send(get("/api/nodes/core"));
        assertEquals(HttpResponseStatus.OK, initial.status());
        Map<String, Object> initialJson = json(body(initial));
        assertEquals("STOPPED", initialJson.get("state"));
        assertEquals("windows-amd64", initialJson.get("platform"));

        FullHttpResponse retryNative = send(write(HttpMethod.POST, "/api/nodes/core/retry", ""));
        assertEquals(HttpResponseStatus.OK, retryNative.status());
        assertEquals("active 为原生时重试不启动内核", 0, runtime.launchCalls);
        retryNative.release();

        FullHttpResponse pathMissing = send(write(HttpMethod.POST, "/api/nodes/core/install",
                "{\"mode\":\"path\"}"));
        assertEquals(HttpResponseStatus.BAD_REQUEST, pathMissing.status());
        pathMissing.release();

        FullHttpResponse badMode = send(write(HttpMethod.POST, "/api/nodes/core/install",
                "{\"mode\":\"bogus\"}"));
        assertEquals(HttpResponseStatus.BAD_REQUEST, badMode.status());
        badMode.release();

        String customPath = dataDir.resolve("custom-sing-box").toString();
        FullHttpResponse pathSaved = send(write(HttpMethod.POST, "/api/nodes/core/install",
                "{\"mode\":\"path\",\"path\":\"" + customPath.replace("\\", "\\\\") + "\"}"));
        assertEquals(HttpResponseStatus.OK, pathSaved.status());
        assertEquals(customPath, coreSettingsStore.binaryPath());
        assertEquals("保存路径模式不应触发下载器", 0, binaryManager.ensureCalls);
        assertTrue(body(pathSaved).contains("\"state\""));
        assertEquals("STOPPED", json(body(send(get("/api/nodes/core")))).get("state"));

        FullHttpResponse download = send(write(HttpMethod.POST, "/api/nodes/core/install",
                "{\"mode\":\"download\"}"));
        assertEquals(HttpResponseStatus.OK, download.status());
        assertEquals(1, binaryManager.ensureCalls);
        Map<String, Object> downloadJson = json(body(download));
        assertEquals(Paths.get("/opt/sing-box").toString(), downloadJson.get("binaryPath"));
        assertEquals("sing-box 1.0.0", downloadJson.get("version"));
        assertEquals("windows-amd64", downloadJson.get("platform"));

        binaryManager.ensureFailure = new IOException("下载 sing-box 内核失败：网络错误");
        FullHttpResponse downloadFailed = send(write(HttpMethod.POST, "/api/nodes/core/install",
                "{\"mode\":\"download\"}"));
        assertEquals(HttpResponseStatus.BAD_GATEWAY, downloadFailed.status());
        String downloadError = String.valueOf(json(body(downloadFailed)).get("error"));
        assertTrue(downloadError.contains("下载 sing-box 内核失败"));
        assertEquals(2, binaryManager.ensureCalls);
        binaryManager.ensureFailure = null;

        seed(Collections.singletonList(vless("n1", "内核节点")), Collections.<Subscription>emptyList(),
                "n1");
        runtime.launchFailure = new IOException("sing-box 内核不可用，重试失败");
        FullHttpResponse retryFailed = send(write(HttpMethod.POST, "/api/nodes/core/retry", ""));
        assertEquals(HttpResponseStatus.BAD_GATEWAY, retryFailed.status());
        assertTrue(String.valueOf(json(body(retryFailed)).get("error")).contains("重试失败"));
        assertEquals("n1", store.snapshot().getActiveNodeId());

        runtime.launchFailure = null;
        int launchesBefore = runtime.launchCalls;
        FullHttpResponse retried = send(write(HttpMethod.POST, "/api/nodes/core/retry", ""));
        assertEquals(HttpResponseStatus.OK, retried.status());
        Map<String, Object> retriedJson = json(body(retried));
        assertEquals("RUNNING", retriedJson.get("state"));
        assertEquals(launchesBefore + 1, runtime.launchCalls);
        assertEquals("n1", store.snapshot().getActiveNodeId());
    }

    @Test
    public void testExecutorRejectionReturns503() throws Exception {
        NodeApiExecutor closedExecutor = new NodeApiExecutor();
        closedExecutor.close();
        NodeApiHandler handler = new NodeApiHandler(nodeService, subscriptionService, outboundManager,
                binaryManager, coreSettingsStore, closedExecutor);
        AdminHttpHandler closedAdmin = new AdminHttpHandler(new TrafficMonitor(), new JvmMetricsCollector(),
                Runnable::run, rulesStore, null, configExecutor, registry, handler);

        FullHttpResponse response = send(closedAdmin, get("/api/nodes"));
        assertEquals(HttpResponseStatus.SERVICE_UNAVAILABLE, response.status());
        assertTrue(body(response).contains("\"error\""));
    }

    // ------------------------------------------------------------ helpers

    private void seed(List<ProxyNode> nodes, List<Subscription> subscriptions, String activeNodeId)
            throws IOException {
        store.save(new NodeCatalog(new ArrayList<ProxyNode>(nodes),
                new ArrayList<Subscription>(subscriptions), activeNodeId));
    }

    private static ProxyNode vless(String id, String name) {
        return ProxyNode.builder()
                .id(id).name(name).protocol(ProtocolType.VLESS)
                .server("jp.example.com").port(443)
                .source(com.kdyzm.trojan.client.netty.proxy.NodeSource.MANUAL)
                .uuid("11111111-2222-3333-4444-555555555555")
                .flow("xtls-rprx-vision").transport("tcp").security("reality")
                .sni("www.microsoft.com").publicKey(REALITY_PUBLIC_KEY).shortId("1234")
                .allowInsecure(false)
                .build();
    }

    private FullHttpResponse send(FullHttpRequest request) throws Exception {
        return send(admin, request);
    }

    private FullHttpResponse send(AdminHttpHandler handler, FullHttpRequest request) throws Exception {
        EmbeddedChannel channel = new EmbeddedChannel(handler);
        try {
            channel.writeInbound(request);
            long deadline = System.currentTimeMillis() + 5000;
            FullHttpResponse response = null;
            while (response == null && System.currentTimeMillis() < deadline) {
                channel.runPendingTasks();
                response = channel.readOutbound();
                if (response == null) {
                    Thread.sleep(5);
                }
            }
            assertNotNull("等待响应超时", response);
            channel.runPendingTasks();
            return response;
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static String body(FullHttpResponse response) {
        String text = response.content().toString(CharsetUtil.UTF_8);
        response.release();
        return text;
    }

    private static FullHttpRequest get(String uri) {
        DefaultFullHttpRequest request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1,
                HttpMethod.GET, uri);
        request.headers().set("Host", "127.0.0.1:10810");
        return request;
    }

    private static FullHttpRequest withHost(FullHttpRequest request, String host) {
        request.headers().set("Host", host);
        return request;
    }

    private static FullHttpRequest write(HttpMethod method, String uri, String body) {
        return write(method, uri, body, true);
    }

    private static FullHttpRequest write(HttpMethod method, String uri, String body,
                                         boolean withAdminHeader) {
        DefaultFullHttpRequest request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, method, uri,
                body == null ? Unpooled.EMPTY_BUFFER : Unpooled.copiedBuffer(body, CharsetUtil.UTF_8));
        request.headers().set("Host", "127.0.0.1:10810");
        if (withAdminHeader) {
            request.headers().set("X-Routing-Admin", "1");
            request.headers().set("Origin", "http://127.0.0.1:10810");
        }
        return request;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(String text) {
        Object loaded = new Yaml(new SafeConstructor()).load(text);
        assertTrue("响应不是 JSON 对象: " + text, loaded instanceof Map);
        Map<String, Object> result = new HashMap<String, Object>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) loaded).entrySet()) {
            result.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        assertTrue("应为对象: " + value, value instanceof Map);
        Map<String, Object> result = new HashMap<String, Object>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            result.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object value) {
        assertTrue("应为数组: " + value, value instanceof List);
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Object item : (List<Object>) value) {
            result.add(map(item));
        }
        return result;
    }

    private static final class FakeFetcher implements SubscriptionFetcher {

        private final Map<String, String> contents = new HashMap<String, String>();
        private IOException failure;

        @Override
        public String fetch(String url) throws IOException {
            if (failure != null) {
                throw failure;
            }
            if (!contents.containsKey(url)) {
                throw new IOException("未配置的订阅地址");
            }
            return contents.get(url);
        }
    }

    private static final class FakeRuntime implements SingBoxRuntime {

        private CoreStatus status = new CoreStatus(CoreStatus.State.STOPPED, "windows-amd64",
                null, null, null, null);
        private IOException launchFailure;
        private SingBoxInstance current;
        private int launchCalls;
        private int activateCalls;
        private int stopCalls;

        @Override
        public SingBoxInstance launch(ProxyNode node) throws IOException {
            launchCalls++;
            if (launchFailure != null) {
                throw launchFailure;
            }
            return new SingBoxInstance(19000 + launchCalls, 100 + launchCalls, node);
        }

        @Override
        public void activate(SingBoxInstance instance) {
            activateCalls++;
            current = instance;
            status = new CoreStatus(CoreStatus.State.RUNNING, "windows-amd64", "/opt/sing-box",
                    "sing-box 1.0.0", null, instance.port());
        }

        @Override
        public void stopCurrent() {
            stopCalls++;
            current = null;
            status = new CoreStatus(CoreStatus.State.STOPPED, "windows-amd64", "/opt/sing-box",
                    "sing-box 1.0.0", null, null);
        }

        @Override
        public void discard(SingBoxInstance instance) {
            if (instance == current) {
                current = null;
            }
        }

        @Override
        public CoreStatus status() {
            return status;
        }
    }

    private static final class FakeBinaryManager extends SingBoxBinaryManager {

        private int ensureCalls;
        private IOException ensureFailure;
        private Path resolveResult;
        private String versionResult = "sing-box 1.0.0";

        private FakeBinaryManager(DataPaths dataPaths, CoreSettingsStore settingsStore) {
            super(dataPaths, settingsStore, (GeoDownloadSettingsStore) null, null);
        }

        @Override
        public Path ensureAvailable() throws IOException {
            ensureCalls++;
            if (ensureFailure != null) {
                throw ensureFailure;
            }
            resolveResult = Paths.get("/opt/sing-box");
            return resolveResult;
        }

        @Override
        public Path resolve() {
            return resolveResult;
        }

        @Override
        public String version() {
            return versionResult;
        }
    }
}
