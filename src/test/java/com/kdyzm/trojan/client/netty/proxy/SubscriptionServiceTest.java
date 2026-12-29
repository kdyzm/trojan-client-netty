package com.kdyzm.trojan.client.netty.proxy;

import com.kdyzm.trojan.client.netty.geo.GeoDownloader;
import com.kdyzm.trojan.client.netty.geo.GeoDownloadSettings;
import com.kdyzm.trojan.client.netty.geo.GeoDownloadSettingsStore;
import com.kdyzm.trojan.client.netty.outbound.ActiveNodeSwitcher;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.net.MalformedURLException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * SubscriptionService 订阅预览、导入、刷新、删除与 HttpSubscriptionFetcher 单元测试。
 */
public class SubscriptionServiceTest {

    /**
     * 合法 32 字节 Reality 公钥的 URL-safe Base64（无 padding，43 字符）。
     */
    private static final String REALITY_PUBLIC_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY";

    private static final ProxyCodecRegistry REGISTRY = new ProxyCodecRegistry();

    private static final SubscriptionParser PARSER = new SubscriptionParser(REGISTRY);

    private static final String VLESS_REALITY_LINK =
            "vless://11111111-2222-3333-4444-555555555555@jp.example.com:443"
                    + "?encryption=none&security=reality&sni=www.microsoft.com&fp=chrome"
                    + "&pbk=" + REALITY_PUBLIC_KEY + "&sid=1234&type=tcp&flow=xtls-rprx-vision"
                    + "#JP%20Reality";

    private static final String VLESS_REALITY_2_LINK =
            "vless://22222222-3333-4444-5555-666666666666@kr.example.com:443"
                    + "?encryption=none&security=reality&sni=www.microsoft.com&fp=chrome"
                    + "&pbk=" + REALITY_PUBLIC_KEY + "&sid=5678&type=tcp&flow=xtls-rprx-vision"
                    + "#KR%20Reality";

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

    private static final String UNKNOWN_PARAM_LINK =
            "vless://11111111-2222-3333-4444-555555555555@bad.example.com:443"
                    + "?security=tls&foo=bar#BadParam";

    private static final String INVALID_REALITY_LINK =
            "vless://11111111-2222-3333-4444-555555555555@bad-reality.example.com:443"
                    + "?security=reality&type=tcp&flow=xtls-rprx-vision#Bad%20Reality";

    private static final String INVALID_HY2_MPORT_LINK =
            "hysteria2://hy2-secret-pass@bad-mport.example.com:443"
                    + "?sni=bad-mport.example.com&mport=not-a-range#Bad%20Mport";

    private static final String INVALID_HY2_OBFS_LINK =
            "hysteria2://obfs-secret-pass@bad-obfs.example.com:443"
                    + "?sni=bad-obfs.example.com&obfs=salamander#Bad%20Obfs";

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private Path nodesFile;
    private NodeStore store;
    private RecordingSwitcher switcher;
    private ConfigProperties properties;
    private NodeService nodeService;
    private FakeFetcher fetcher;
    private SubscriptionService service;

    @Before
    public void setUp() {
        nodesFile = tempFolder.getRoot().toPath().resolve("nodes.yml");
        store = new NodeStore(nodesFile);
        store.load();
        switcher = new RecordingSwitcher();
        properties = new ConfigProperties();
        properties.setTrojanServerHost("trojan.example.com");
        properties.setTrojanServerPort(443);
        properties.setTrojanPassword("s3cr3t-password");
        nodeService = new NodeService(store, switcher, properties);
        fetcher = new FakeFetcher();
        service = new SubscriptionService(store, nodeService, fetcher, PARSER);
    }

    // ---------------------------------------------------------------- preview

    @Test
    public void testPreviewMixedContentGroupsNodesAndUnsupported() throws IOException {
        String content = "# header\n"
                + VLESS_REALITY_LINK + "\n"
                + VLESS_REALITY_2_LINK + "\n"
                + VLESS_WS_LINK + "\n"
                + HY2_LINK + "\n"
                + SS_LINK + "\n"
                + UNKNOWN_PARAM_LINK;
        String url = "https://sub.example.com/preview?token=secret";
        fetcher.contents.put(url, content);

        SubscriptionPreview preview = service.preview("  " + url + "  ");

        assertEquals(Collections.singletonList(url), fetcher.fetchedUrls);
        assertEquals(6, preview.getTotal());
        assertEquals(4, preview.getSupported());
        assertEquals(2, preview.getUnsupported().size());
        assertEquals("ss", preview.getUnsupported().get(0).getScheme());
        assertTrue(preview.getUnsupported().get(0).getReason().contains("不可解析"));
        assertTrue(preview.getUnsupported().get(1).getReason().contains("不支持参数"));
        assertTrue(preview.getUnsupported().get(1).getReason().contains("foo"));

        assertEquals(3, preview.getGroups().size());
        SubscriptionPreview.PreviewGroup realityGroup = preview.getGroups().get(0);
        assertEquals(ProtocolType.VLESS, realityGroup.getProtocol());
        assertEquals(2, realityGroup.getCount());
        assertEquals("Reality/TCP", realityGroup.getDetail());
        SubscriptionPreview.PreviewGroup wsGroup = preview.getGroups().get(1);
        assertEquals(ProtocolType.VLESS, wsGroup.getProtocol());
        assertEquals(1, wsGroup.getCount());
        assertEquals("TLS/WS", wsGroup.getDetail());
        SubscriptionPreview.PreviewGroup hy2Group = preview.getGroups().get(2);
        assertEquals(ProtocolType.HYSTERIA2, hy2Group.getProtocol());
        assertEquals(1, hy2Group.getCount());
        assertEquals("QUIC", hy2Group.getDetail());

        ParsedSubscription parsed = PARSER.parse(content);
        assertEquals(4, preview.getNodes().size());
        for (int i = 0; i < parsed.getNodes().size(); i++) {
            ProxyNode expected = parsed.getNodes().get(i);
            SubscriptionPreview.PreviewNode previewNode = preview.getNodes().get(i);
            assertEquals(expected.getSourceKey(), previewNode.getKey());
            assertEquals(expected.getName(), previewNode.getName());
            assertEquals(expected.getProtocol(), previewNode.getProtocol());
            assertEquals(expected.getServer(), previewNode.getServer());
            assertEquals(expected.getPort(), previewNode.getPort());
        }
        assertEquals("Reality · Vision", preview.getNodes().get(0).getSummary());
        assertEquals("Reality · Vision", preview.getNodes().get(1).getSummary());
        assertEquals("TLS · WS", preview.getNodes().get(2).getSummary());
        assertEquals("QUIC · 端口跳跃 · obfs", preview.getNodes().get(3).getSummary());

        assertTrue("预览不应修改 store 节点", store.snapshot().getNodes().isEmpty());
        assertTrue("预览不应修改 store 订阅", store.snapshot().getSubscriptions().isEmpty());
        assertTrue("预览不应触发出站切换", switcher.calls.isEmpty());
    }

    @Test
    public void testPreviewParseFailureAndFetchFailurePropagate() throws IOException {
        String url = "https://sub.example.com/bad";
        fetcher.contents.put(url, "!!!not-base64!!!");
        try {
            service.preview(url);
            fail("解析失败应抛出 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertEquals("订阅内容无法解析", expected.getMessage());
        }

        String missingUrl = "https://sub.example.com/unreachable";
        fetcher.failure = new IOException("网络不可达");
        try {
            service.preview(missingUrl);
            fail("拉取失败应抛出 IOException");
        } catch (IOException expected) {
            assertEquals("网络不可达", expected.getMessage());
        }
    }

    // ---------------------------------------------------------------- import

    @Test
    public void testImportCreatesSubscriptionAndImportsSelectedSubsetInParsedOrder() throws IOException {
        String url = "https://sub.example.com/a?token=secret";
        String content = VLESS_REALITY_LINK + "\n" + VLESS_WS_LINK + "\n" + HY2_LINK;
        fetcher.contents.put(url, content);
        ParsedSubscription parsed = PARSER.parse(content);
        List<String> selectedKeys = Arrays.asList(
                parsed.getNodes().get(1).getSourceKey(), parsed.getNodes().get(0).getSourceKey());

        SubscriptionService.ImportResult result = service.importSubscription(
                " 我的订阅 ", "  " + url + "  ", selectedKeys, false, null);

        assertEquals(2, result.getImportedCount());
        assertNotNull(result.getSubscriptionId());
        UUID.fromString(result.getSubscriptionId());
        assertEquals(Collections.singletonList(url), fetcher.fetchedUrls);
        assertTrue("导入不应触发出站切换", switcher.calls.isEmpty());

        NodeCatalog snapshot = store.snapshot();
        assertEquals(1, snapshot.getSubscriptions().size());
        Subscription subscription = snapshot.getSubscriptions().get(0);
        assertEquals(result.getSubscriptionId(), subscription.getId());
        assertEquals("我的订阅", subscription.getName());
        assertEquals(url, subscription.getUrl());
        assertTrue(subscription.getUpdatedAt() > 0);
        assertNull(subscription.getLastError());
        assertEquals(NativeNode.NATIVE_ID, snapshot.getActiveNodeId());

        assertEquals(2, snapshot.getNodes().size());
        ProxyNode first = snapshot.getNodes().get(0);
        ProxyNode second = snapshot.getNodes().get(1);
        assertEquals("JP Reality", first.getName());
        assertEquals("JP WS", second.getName());
        assertEquals(parsed.getNodes().get(0).getSourceKey(), first.getSourceKey());
        assertEquals(parsed.getNodes().get(1).getSourceKey(), second.getSourceKey());
        for (ProxyNode node : snapshot.getNodes()) {
            assertEquals(NodeSource.SUBSCRIPTION, node.getSource());
            assertEquals(result.getSubscriptionId(), node.getSubscriptionId());
            UUID.fromString(node.getId());
            ProtocolValidator.validate(node);
        }
        assertFalse(first.getId().equals(second.getId()));

        NodeStore reloaded = new NodeStore(nodesFile);
        reloaded.load();
        assertEquals(2, reloaded.snapshot().getNodes().size());
        assertEquals(url, reloaded.snapshot().getSubscriptions().get(0).getUrl());
    }

    @Test
    public void testImportSameUrlMergesWithoutDuplicateSubscription() throws IOException {
        String url = "https://sub.example.com/merge";
        String contentV1 = VLESS_REALITY_LINK + "\n" + VLESS_WS_LINK + "\n" + HY2_LINK;
        fetcher.contents.put(url, contentV1);
        ParsedSubscription parsedV1 = PARSER.parse(contentV1);
        SubscriptionService.ImportResult first = service.importSubscription(
                "订阅 A", url, keysOf(parsedV1), false, null);
        String subId = first.getSubscriptionId();
        ProxyNode oldReality = findByName(store.snapshot(), "JP Reality");
        ProxyNode oldWs = findByName(store.snapshot(), "JP WS");
        ProxyNode oldHy2 = findByName(store.snapshot(), "JP Hy2");
        assertNotNull(oldReality);
        assertNotNull(oldWs);
        assertNotNull(oldHy2);

        String renamedReality = VLESS_REALITY_LINK.replace(
                "#JP%20Reality", "#JP%20Reality%20%E6%94%B9%E5%90%8D");
        String contentV2 = renamedReality + "\n" + VLESS_WS_LINK + "\n" + VLESS_REALITY_2_LINK;
        fetcher.contents.put(url, contentV2);
        ParsedSubscription parsedV2 = PARSER.parse(contentV2);
        // 只选中改名后的 Reality（同 key 更新）与新增的 Reality2；不选 WS，旧 WS/Hy2 保持不变
        List<String> selectedKeys = Arrays.asList(
                parsedV2.getNodes().get(2).getSourceKey(), parsedV2.getNodes().get(0).getSourceKey());

        SubscriptionService.ImportResult second = service.importSubscription(
                "新名字", " " + url + " ", selectedKeys, false, null);

        assertEquals(subId, second.getSubscriptionId());
        assertEquals(2, second.getImportedCount());
        NodeCatalog snapshot = store.snapshot();
        assertEquals(1, snapshot.getSubscriptions().size());
        assertEquals("订阅 A", snapshot.getSubscriptions().get(0).getName());
        assertEquals(url, snapshot.getSubscriptions().get(0).getUrl());
        assertEquals(4, snapshot.getNodes().size());

        ProxyNode updatedReality = findByName(snapshot, "JP Reality 改名");
        assertNotNull(updatedReality);
        assertEquals(oldReality.getId(), updatedReality.getId());
        assertEquals(parsedV2.getNodes().get(0).getSourceKey(), updatedReality.getSourceKey());
        assertEquals(subId, updatedReality.getSubscriptionId());
        assertEquals(NodeSource.SUBSCRIPTION, updatedReality.getSource());

        ProxyNode added = findByName(snapshot, "KR Reality");
        assertNotNull(added);
        assertFalse(oldReality.getId().equals(added.getId()));
        assertEquals(subId, added.getSubscriptionId());
        assertEquals(parsedV2.getNodes().get(2).getSourceKey(), added.getSourceKey());

        ProxyNode keptWs = findByName(snapshot, "JP WS");
        assertNotNull(keptWs);
        assertEquals(oldWs.getId(), keptWs.getId());
        ProxyNode keptHy2 = findByName(snapshot, "JP Hy2");
        assertNotNull(keptHy2);
        assertEquals(oldHy2.getId(), keptHy2.getId());
        assertTrue("非 active 节点合并不应触发出站切换", switcher.calls.isEmpty());
    }

    @Test
    public void testImportDeduplicatesNamesAgainstAllNonNativeNodes() throws IOException {
        ProxyNode manual = ProxyNode.builder()
                .id("manual-1").name("JP Reality").protocol(ProtocolType.VLESS)
                .server("manual.example.com").port(443).source(NodeSource.MANUAL)
                .uuid("99999999-9999-9999-9999-999999999999").build();
        ProxyNode otherSubNode = ProxyNode.builder()
                .id("other-1").name("JP WS").protocol(ProtocolType.VLESS)
                .server("other.example.com").port(443).source(NodeSource.SUBSCRIPTION)
                .subscriptionId("other-sub").sourceKey("sha256:other")
                .uuid("88888888-8888-8888-8888-888888888888").build();
        Subscription otherSub = new Subscription("other-sub", "其他订阅",
                "https://other.example.com/sub", 1L, null);
        seed(Arrays.asList(manual, otherSubNode), Collections.singletonList(otherSub), NativeNode.NATIVE_ID);

        String url = "https://sub.example.com/dedupe";
        String content = VLESS_REALITY_LINK + "\n" + VLESS_WS_LINK;
        fetcher.contents.put(url, content);
        ParsedSubscription parsed = PARSER.parse(content);

        SubscriptionService.ImportResult result = service.importSubscription(
                "", url, keysOf(parsed), false, null);

        assertEquals(2, result.getImportedCount());
        NodeCatalog snapshot = store.snapshot();
        assertEquals(4, snapshot.getNodes().size());
        assertEquals(2, snapshot.getSubscriptions().size());
        Subscription created = findSubscription(snapshot, result.getSubscriptionId());
        assertNotNull(created);
        assertEquals("sub.example.com", created.getName());
        assertNotNull(findByName(snapshot, "JP Reality #2"));
        assertNotNull(findByName(snapshot, "JP WS #2"));
        assertEquals("JP Reality", findById(snapshot, "manual-1").getName());
        assertEquals("JP WS", findById(snapshot, "other-1").getName());
    }

    @Test
    public void testImportReplaceExistingRemovesUnselectedOldNodesAndKeepsIds() throws IOException {
        String url = "https://sub.example.com/replace";
        String content = VLESS_REALITY_LINK + "\n" + VLESS_WS_LINK + "\n" + HY2_LINK;
        fetcher.contents.put(url, content);
        ParsedSubscription parsed = PARSER.parse(content);
        SubscriptionService.ImportResult first = service.importSubscription(
                "替换订阅", url, keysOf(parsed), false, null);
        String subId = first.getSubscriptionId();
        ProxyNode oldReality = findByName(store.snapshot(), "JP Reality");
        assertNotNull(oldReality);

        List<String> selected = Arrays.asList(
                parsed.getNodes().get(0).getSourceKey(), parsed.getNodes().get(2).getSourceKey());
        SubscriptionService.ImportResult second = service.importSubscription(
                "忽略名称", url, selected, true, null);

        assertEquals(subId, second.getSubscriptionId());
        assertEquals(2, second.getImportedCount());
        NodeCatalog snapshot = store.snapshot();
        assertEquals(1, snapshot.getSubscriptions().size());
        assertEquals("替换订阅", snapshot.getSubscriptions().get(0).getName());
        assertEquals(2, snapshot.getNodes().size());
        assertNull(findByName(snapshot, "JP WS"));
        ProxyNode reality = findByName(snapshot, "JP Reality");
        assertNotNull(reality);
        assertEquals(oldReality.getId(), reality.getId());
        assertNotNull(findByName(snapshot, "JP Hy2"));
        assertTrue(switcher.calls.isEmpty());
    }

    @Test
    public void testImportReplaceExistingRemovingActiveFallsBackToNative() throws IOException {
        String url = "https://sub.example.com/replace-active";
        String content = VLESS_REALITY_LINK + "\n" + VLESS_WS_LINK;
        fetcher.contents.put(url, content);
        ParsedSubscription parsed = PARSER.parse(content);
        SubscriptionService.ImportResult first = service.importSubscription(
                "订阅", url, keysOf(parsed), false, null);
        ProxyNode active = findByName(store.snapshot(), "JP Reality");
        assertNotNull(active);
        nodeService.switchActive(active.getId());
        switcher.calls.clear();

        SubscriptionService.ImportResult second = service.importSubscription(
                "订阅", url, Collections.singletonList(parsed.getNodes().get(1).getSourceKey()),
                true, first.getSubscriptionId());

        assertEquals(first.getSubscriptionId(), second.getSubscriptionId());
        assertEquals(Collections.singletonList("activateNative"), switcher.calls);
        assertEquals(active.getId(), switcher.activeAtActivateNative.get(0));
        NodeCatalog snapshot = store.snapshot();
        assertEquals(NativeNode.NATIVE_ID, snapshot.getActiveNodeId());
        assertEquals(1, snapshot.getNodes().size());
        assertEquals("JP WS", snapshot.getNodes().get(0).getName());
    }

    @Test
    public void testImportReplaceExistingKeepingActiveNodeKeepsActive() throws IOException {
        String url = "https://sub.example.com/replace-keep-active";
        String content = VLESS_REALITY_LINK + "\n" + VLESS_WS_LINK;
        fetcher.contents.put(url, content);
        ParsedSubscription parsed = PARSER.parse(content);
        SubscriptionService.ImportResult first = service.importSubscription(
                "订阅", url, keysOf(parsed), false, null);
        ProxyNode active = findByName(store.snapshot(), "JP Reality");
        assertNotNull(active);
        nodeService.switchActive(active.getId());
        switcher.calls.clear();

        service.importSubscription("订阅", url, keysOf(parsed), true, first.getSubscriptionId());

        assertTrue("active 节点仍在选中集合内不应切回原生", switcher.calls.isEmpty());
        NodeCatalog snapshot = store.snapshot();
        assertEquals(active.getId(), snapshot.getActiveNodeId());
        assertEquals(active.getId(), findByName(snapshot, "JP Reality").getId());
    }

    @Test
    public void testImportWithExplicitSubscriptionIdUsesProvidedUrlAndExistingName() throws IOException {
        String url1 = "https://sub.example.com/one";
        String content = VLESS_REALITY_LINK;
        fetcher.contents.put(url1, content);
        ParsedSubscription parsed = PARSER.parse(content);
        SubscriptionService.ImportResult first = service.importSubscription(
                "原订阅名", url1, keysOf(parsed), false, null);

        String url2 = "https://mirror.example.com/two?token=xyz";
        fetcher.contents.put(url2, content);
        SubscriptionService.ImportResult second = service.importSubscription(
                "新名称", url2, keysOf(parsed), false, first.getSubscriptionId());

        assertEquals(first.getSubscriptionId(), second.getSubscriptionId());
        assertEquals(1, second.getImportedCount());
        assertEquals(url2, fetcher.fetchedUrls.get(1));
        NodeCatalog snapshot = store.snapshot();
        assertEquals(1, snapshot.getSubscriptions().size());
        Subscription subscription = snapshot.getSubscriptions().get(0);
        assertEquals(first.getSubscriptionId(), subscription.getId());
        assertEquals("原订阅名", subscription.getName());
        assertEquals(url1, subscription.getUrl());
        assertEquals(1, snapshot.getNodes().size());
        assertEquals(first.getSubscriptionId(), snapshot.getNodes().get(0).getSubscriptionId());
    }

    @Test
    public void testImportMergeActiveFieldChangeFailureKeepsStoreUnchanged() throws IOException {
        String url = "https://sub.example.com/import-active-fail";
        fetcher.contents.put(url, VLESS_REALITY_LINK);
        ParsedSubscription parsed = PARSER.parse(VLESS_REALITY_LINK);
        ProxyNode oldActive = parsed.getNodes().get(0).toBuilder()
                .id("n1").name("旧节点").source(NodeSource.SUBSCRIPTION)
                .subscriptionId("sub-1").sni("old-sni.example.com").build();
        seed(Collections.singletonList(oldActive), Collections.singletonList(
                new Subscription("sub-1", "旧订阅", url, 100L, "旧错误")), "n1");
        switcher.activateNodeFailure = new IOException("内核启动失败");

        try {
            service.importSubscription("新名称", url, keysOf(parsed), false, null);
            fail("激活失败应抛出 IOException");
        } catch (IOException expected) {
            assertEquals("内核启动失败", expected.getMessage());
        }

        assertEquals(Collections.singletonList("activateNode"), switcher.calls);
        assertEquals("旧节点", switcher.storeNameAtActivate.get(0));
        NodeCatalog snapshot = store.snapshot();
        ProxyNode stored = snapshot.getNodes().get(0);
        assertEquals("n1", stored.getId());
        assertEquals("旧节点", stored.getName());
        assertEquals("old-sni.example.com", stored.getSni());
        assertEquals("n1", snapshot.getActiveNodeId());
        assertEquals(1, snapshot.getSubscriptions().size());
        assertEquals("旧订阅", snapshot.getSubscriptions().get(0).getName());
        assertEquals(100L, snapshot.getSubscriptions().get(0).getUpdatedAt());
        assertEquals("旧错误", snapshot.getSubscriptions().get(0).getLastError());
    }

    @Test
    public void testPreviewAndImportMoveValidatorInvalidNodesToUnsupported() throws IOException {
        String url = "https://sub.example.com/validate-nodes";
        String content = VLESS_REALITY_LINK + "\n"
                + HY2_LINK + "\n"
                + INVALID_REALITY_LINK + "\n"
                + INVALID_HY2_MPORT_LINK + "\n"
                + INVALID_HY2_OBFS_LINK;
        fetcher.contents.put(url, content);
        ParsedSubscription rawParsed = PARSER.parse(content);
        String invalidRealityKey = rawParsed.getNodes().get(2).getSourceKey();

        SubscriptionPreview preview = service.preview(url);

        assertEquals(5, preview.getTotal());
        assertEquals(2, preview.getSupported());
        assertEquals(2, preview.getNodes().size());
        assertEquals(3, preview.getUnsupported().size());
        ParsedSubscription.UnsupportedLine realityLine = preview.getUnsupported().get(0);
        assertEquals("vless", realityLine.getScheme());
        assertTrue(realityLine.getReason().contains("不可解析"));
        assertTrue(realityLine.getReason().contains("publicKey"));
        ParsedSubscription.UnsupportedLine mportLine = preview.getUnsupported().get(1);
        assertEquals("hysteria2", mportLine.getScheme());
        assertTrue(mportLine.getReason().contains("不可解析"));
        assertTrue(mportLine.getReason().contains("portHopping"));
        assertFalse(mportLine.getReason().contains("hy2-secret-pass"));
        ParsedSubscription.UnsupportedLine obfsLine = preview.getUnsupported().get(2);
        assertEquals("hysteria2", obfsLine.getScheme());
        assertTrue(obfsLine.getReason().contains("不可解析"));
        assertTrue(obfsLine.getReason().contains("obfsPassword"));
        assertFalse(obfsLine.getReason().contains("obfs-secret-pass"));
        assertFalse(realityLine.getReason().contains("11111111-2222-3333-4444-555555555555"));

        assertEquals(2, preview.getGroups().size());
        assertEquals("Reality/TCP", preview.getGroups().get(0).getDetail());
        assertEquals(1, preview.getGroups().get(0).getCount());
        assertEquals("QUIC", preview.getGroups().get(1).getDetail());
        assertEquals(1, preview.getGroups().get(1).getCount());
        List<String> previewKeys = Arrays.asList(
                preview.getNodes().get(0).getKey(), preview.getNodes().get(1).getKey());
        assertFalse(previewKeys.contains(invalidRealityKey));

        SubscriptionService.ImportResult imported = service.importSubscription(
                "校验订阅", url, previewKeys, false, null);

        assertEquals(2, imported.getImportedCount());
        NodeCatalog snapshot = store.snapshot();
        assertEquals(2, snapshot.getNodes().size());
        assertEquals(1, snapshot.getSubscriptions().size());
        for (ProxyNode node : snapshot.getNodes()) {
            ProtocolValidator.validate(node);
        }
        assertNotNull(findByName(snapshot, "JP Reality"));
        assertNotNull(findByName(snapshot, "JP Hy2"));
        assertNull(findByName(snapshot, "Bad Reality"));
        assertNull(findByName(snapshot, "Bad Mport"));
        assertNull(findByName(snapshot, "Bad Obfs"));

        try {
            service.importSubscription("校验订阅", url,
                    Collections.singletonList(invalidRealityKey), false, null);
            fail("校验失败的节点不应可被导入");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("不存在"));
        }
        assertEquals(2, store.snapshot().getNodes().size());
        assertEquals(1, store.snapshot().getSubscriptions().size());
    }

    @Test
    public void testRefreshInvalidActiveNodeFallsBackToNative() throws IOException {
        String url = "https://sub.example.com/refresh-invalid-active";
        fetcher.contents.put(url, INVALID_REALITY_LINK);
        ProxyNode rawInvalid = PARSER.parse(INVALID_REALITY_LINK).getNodes().get(0);
        ProxyNode oldActive = rawInvalid.toBuilder()
                .id("n1").source(NodeSource.SUBSCRIPTION).subscriptionId("sub-1").build();
        seed(Collections.singletonList(oldActive), Collections.singletonList(
                new Subscription("sub-1", "旧订阅", url, 100L, null)), "n1");
        switcher.calls.clear();

        SubscriptionService.RefreshResult result = service.refreshSubscription("sub-1");

        assertEquals(0, result.getAdded());
        assertEquals(0, result.getUpdated());
        assertEquals(1, result.getRemoved());
        assertTrue(result.isActiveFallback());
        assertEquals(Collections.singletonList("activateNative"), switcher.calls);
        NodeCatalog snapshot = store.snapshot();
        assertEquals(NativeNode.NATIVE_ID, snapshot.getActiveNodeId());
        assertTrue(snapshot.getNodes().isEmpty());
        assertEquals(1, snapshot.getSubscriptions().size());
        assertEquals("旧订阅", snapshot.getSubscriptions().get(0).getName());
        assertTrue(snapshot.getSubscriptions().get(0).getUpdatedAt() > 100L);
        assertNull(snapshot.getSubscriptions().get(0).getLastError());
    }

    @Test
    public void testRefreshActiveRenameOnlyUpdatesNameWithoutRestarting() throws IOException {
        String url = "https://sub.example.com/refresh-rename";
        fetcher.contents.put(url, VLESS_REALITY_LINK);
        ParsedSubscription parsed = PARSER.parse(VLESS_REALITY_LINK);
        ProxyNode oldActive = parsed.getNodes().get(0).toBuilder()
                .id("n1").name("旧名").source(NodeSource.SUBSCRIPTION)
                .subscriptionId("sub-1").build();
        seed(Collections.singletonList(oldActive), Collections.singletonList(
                new Subscription("sub-1", "旧订阅", url, 100L, null)), "n1");
        switcher.calls.clear();

        SubscriptionService.RefreshResult result = service.refreshSubscription("sub-1");

        assertEquals(0, result.getAdded());
        assertEquals(1, result.getUpdated());
        assertEquals(0, result.getRemoved());
        assertFalse(result.isActiveFallback());
        assertTrue("仅名称变化不应重启内核", switcher.calls.isEmpty());
        NodeCatalog snapshot = store.snapshot();
        assertEquals("n1", snapshot.getActiveNodeId());
        ProxyNode stored = snapshot.getNodes().get(0);
        assertEquals("n1", stored.getId());
        assertEquals("JP Reality", stored.getName());
    }

    @Test
    public void testImportRejectsMissingSubscriptionIdAndInvalidSelection() throws IOException {
        String url = "https://sub.example.com/validate";
        fetcher.contents.put(url, VLESS_REALITY_LINK);
        ParsedSubscription parsed = PARSER.parse(VLESS_REALITY_LINK);

        try {
            service.importSubscription("x", url, keysOf(parsed), false, "missing-sub");
            fail("不存在的订阅 id 应被拒绝");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("订阅不存在"));
        }
        assertTrue("不存在的订阅不应触发拉取", fetcher.fetchedUrls.isEmpty());

        try {
            service.importSubscription("x", url, Collections.<String>emptyList(), false, null);
            fail("空 nodeKeys 应被拒绝");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("选择"));
        }
        try {
            service.importSubscription("x", url, null, false, null);
            fail("null nodeKeys 应被拒绝");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("选择"));
        }
        try {
            service.importSubscription("x", url, Collections.singletonList("sha256:not-exist"), false, null);
            fail("未匹配到节点应被拒绝");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("不存在"));
        }
        assertTrue(store.snapshot().getNodes().isEmpty());
        assertTrue(store.snapshot().getSubscriptions().isEmpty());
    }

    @Test
    public void testImportParseFailureDoesNotCreateSubscription() throws IOException {
        String url = "https://sub.example.com/parse-fail";
        fetcher.contents.put(url, "!!!not-base64!!!");

        try {
            service.importSubscription("x", url, Collections.singletonList("sha256:x"), false, null);
            fail("解析失败应抛出 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertEquals("订阅内容无法解析", expected.getMessage());
        }
        assertTrue(store.snapshot().getNodes().isEmpty());
        assertTrue(store.snapshot().getSubscriptions().isEmpty());
    }

    @Test
    public void testImportDefaultSubscriptionNameFallsBackToDefaultWhenHostMissing() throws IOException {
        String url = "https:///relative-without-host";
        fetcher.contents.put(url, VLESS_REALITY_LINK);
        ParsedSubscription parsed = PARSER.parse(VLESS_REALITY_LINK);

        SubscriptionService.ImportResult result = service.importSubscription(
                "  ", url, keysOf(parsed), false, null);

        Subscription created = findSubscription(store.snapshot(), result.getSubscriptionId());
        assertNotNull(created);
        assertEquals("订阅", created.getName());
    }

    // ---------------------------------------------------------------- refresh

    @Test
    public void testStoredUrlIsPersistedAndRefreshUsesFullUrl() throws IOException {
        String url = "https://sub.example.com/link?token=abc123&flag=1";
        fetcher.contents.put(url, VLESS_REALITY_LINK);
        ParsedSubscription parsed = PARSER.parse(VLESS_REALITY_LINK);
        SubscriptionService.ImportResult imported = service.importSubscription(
                "S", url, keysOf(parsed), false, null);
        assertEquals(url, store.snapshot().getSubscriptions().get(0).getUrl());

        NodeStore reloaded = new NodeStore(nodesFile);
        reloaded.load();
        assertEquals(url, reloaded.snapshot().getSubscriptions().get(0).getUrl());

        fetcher.fetchedUrls.clear();
        SubscriptionService.RefreshResult refreshed = service.refreshSubscription(imported.getSubscriptionId());

        assertEquals(Collections.singletonList(url), fetcher.fetchedUrls);
        assertEquals(0, refreshed.getAdded());
        assertEquals(1, refreshed.getUpdated());
        assertEquals(0, refreshed.getRemoved());
        assertFalse(refreshed.isActiveFallback());
        assertEquals(url, store.snapshot().getSubscriptions().get(0).getUrl());
    }

    @Test
    public void testRefreshReconcilesAddsUpdatesNamesAndRemoves() throws IOException {
        String url = "https://sub.example.com/reconcile";
        String contentV1 = VLESS_REALITY_LINK + "\n" + VLESS_WS_LINK + "\n" + HY2_LINK;
        fetcher.contents.put(url, contentV1);
        ParsedSubscription parsedV1 = PARSER.parse(contentV1);
        SubscriptionService.ImportResult imported = service.importSubscription(
                "订阅", url, keysOf(parsedV1), false, null);
        ProxyNode oldReality = findByName(store.snapshot(), "JP Reality");
        ProxyNode oldWs = findByName(store.snapshot(), "JP WS");
        ProxyNode oldHy2 = findByName(store.snapshot(), "JP Hy2");
        assertNotNull(oldReality);
        assertNotNull(oldWs);
        assertNotNull(oldHy2);

        String renamedReality = VLESS_REALITY_LINK.replace(
                "#JP%20Reality", "#JP%20Reality%20%E6%96%B0%E5%90%8D");
        String contentV2 = renamedReality + "\n" + VLESS_REALITY_2_LINK;
        fetcher.contents.put(url, contentV2);
        ParsedSubscription parsedV2 = PARSER.parse(contentV2);

        SubscriptionService.RefreshResult result = service.refreshSubscription(imported.getSubscriptionId());

        assertEquals(1, result.getAdded());
        assertEquals(1, result.getUpdated());
        assertEquals(2, result.getRemoved());
        assertFalse(result.isActiveFallback());
        assertTrue("非 active 名称变化不应触发内核切换", switcher.calls.isEmpty());

        NodeCatalog snapshot = store.snapshot();
        assertEquals(2, snapshot.getNodes().size());
        ProxyNode renamed = findByName(snapshot, "JP Reality 新名");
        assertNotNull(renamed);
        assertEquals(oldReality.getId(), renamed.getId());
        assertEquals(parsedV2.getNodes().get(0).getSourceKey(), renamed.getSourceKey());
        ProxyNode added = findByName(snapshot, "KR Reality");
        assertNotNull(added);
        assertFalse(oldReality.getId().equals(added.getId()));
        assertEquals(parsedV2.getNodes().get(1).getSourceKey(), added.getSourceKey());
        assertNull(findById(snapshot, oldWs.getId()));
        assertNull(findById(snapshot, oldHy2.getId()));
        Subscription subscription = snapshot.getSubscriptions().get(0);
        assertEquals("订阅", subscription.getName());
        assertEquals(url, subscription.getUrl());
        assertTrue(subscription.getUpdatedAt() > 0);
        assertNull(subscription.getLastError());
    }

    @Test
    public void testRefreshActiveConnectionChangeReactivatesAndKeepsIdAndActive() throws IOException {
        String url = "https://sub.example.com/refresh-active";
        fetcher.contents.put(url, VLESS_REALITY_LINK);
        ParsedSubscription parsed = PARSER.parse(VLESS_REALITY_LINK);
        ProxyNode parsedNode = parsed.getNodes().get(0);
        ProxyNode oldActive = parsedNode.toBuilder()
                .id("n1").name("旧节点").source(NodeSource.SUBSCRIPTION)
                .subscriptionId("sub-1").sni("old-sni.example.com").build();
        seed(Collections.singletonList(oldActive), Collections.singletonList(
                new Subscription("sub-1", "旧订阅", url, 100L, "旧错误")), "n1");

        SubscriptionService.RefreshResult result = service.refreshSubscription("sub-1");

        assertEquals(0, result.getAdded());
        assertEquals(1, result.getUpdated());
        assertEquals(0, result.getRemoved());
        assertFalse(result.isActiveFallback());
        assertEquals(Collections.singletonList("activateNode"), switcher.calls);
        ProxyNode activated = switcher.activated.get(0);
        assertEquals("n1", activated.getId());
        assertEquals("JP Reality", activated.getName());
        assertEquals("www.microsoft.com", activated.getSni());
        assertEquals(parsedNode.getSourceKey(), activated.getSourceKey());
        assertEquals("激活时 store 仍为旧值", "旧节点", switcher.storeNameAtActivate.get(0));

        NodeCatalog snapshot = store.snapshot();
        assertEquals("n1", snapshot.getActiveNodeId());
        ProxyNode stored = snapshot.getNodes().get(0);
        assertEquals("n1", stored.getId());
        assertEquals("JP Reality", stored.getName());
        assertEquals("www.microsoft.com", stored.getSni());
        assertEquals(parsedNode.getSourceKey(), stored.getSourceKey());
        assertEquals(NodeSource.SUBSCRIPTION, stored.getSource());
        assertEquals("sub-1", stored.getSubscriptionId());
        Subscription storedSub = snapshot.getSubscriptions().get(0);
        assertEquals("旧订阅", storedSub.getName());
        assertEquals(url, storedSub.getUrl());
        assertTrue(storedSub.getUpdatedAt() > 100L);
        assertNull(storedSub.getLastError());
    }

    @Test
    public void testRefreshActiveRemovedFallsBackToNativeAndReportsFallback() throws IOException {
        String url = "https://sub.example.com/refresh-remove";
        String contentV1 = VLESS_REALITY_LINK + "\n" + VLESS_WS_LINK;
        fetcher.contents.put(url, contentV1);
        ParsedSubscription parsedV1 = PARSER.parse(contentV1);
        SubscriptionService.ImportResult imported = service.importSubscription(
                "订阅", url, keysOf(parsedV1), false, null);
        ProxyNode active = findByName(store.snapshot(), "JP Reality");
        ProxyNode oldWs = findByName(store.snapshot(), "JP WS");
        assertNotNull(active);
        assertNotNull(oldWs);
        nodeService.switchActive(active.getId());
        switcher.calls.clear();

        fetcher.contents.put(url, VLESS_WS_LINK);
        SubscriptionService.RefreshResult result = service.refreshSubscription(imported.getSubscriptionId());

        assertEquals(0, result.getAdded());
        assertEquals(1, result.getUpdated());
        assertEquals(1, result.getRemoved());
        assertTrue(result.isActiveFallback());
        assertEquals(Collections.singletonList("activateNative"), switcher.calls);
        assertEquals(active.getId(), switcher.activeAtActivateNative.get(0));

        NodeCatalog snapshot = store.snapshot();
        assertEquals(NativeNode.NATIVE_ID, snapshot.getActiveNodeId());
        assertEquals(1, snapshot.getNodes().size());
        ProxyNode ws = snapshot.getNodes().get(0);
        assertEquals(oldWs.getId(), ws.getId());
        assertEquals("JP WS", ws.getName());
        assertEquals(1, snapshot.getSubscriptions().size());
        assertEquals(imported.getSubscriptionId(), snapshot.getSubscriptions().get(0).getId());
    }

    @Test
    public void testRefreshActiveConnectionChangeFailureKeepsStoreUnchanged() throws IOException {
        String url = "https://sub.example.com/refresh-fail";
        fetcher.contents.put(url, VLESS_REALITY_LINK);
        ParsedSubscription parsed = PARSER.parse(VLESS_REALITY_LINK);
        ProxyNode parsedNode = parsed.getNodes().get(0);
        ProxyNode oldActive = parsedNode.toBuilder()
                .id("n1").name("旧节点").source(NodeSource.SUBSCRIPTION)
                .subscriptionId("sub-1").sni("old-sni.example.com").build();
        seed(Collections.singletonList(oldActive), Collections.singletonList(
                new Subscription("sub-1", "旧订阅", url, 100L, "旧错误")), "n1");
        switcher.activateNodeFailure = new IOException("sing-box 启动失败");

        try {
            service.refreshSubscription("sub-1");
            fail("激活失败应抛出 IOException");
        } catch (IOException expected) {
            assertEquals("sing-box 启动失败", expected.getMessage());
        }

        assertEquals(Collections.singletonList("activateNode"), switcher.calls);
        assertEquals("旧节点", switcher.storeNameAtActivate.get(0));
        NodeCatalog snapshot = store.snapshot();
        assertEquals(1, snapshot.getNodes().size());
        assertEquals(1, snapshot.getSubscriptions().size());
        ProxyNode stored = snapshot.getNodes().get(0);
        assertEquals("n1", stored.getId());
        assertEquals("旧节点", stored.getName());
        assertEquals("old-sni.example.com", stored.getSni());
        assertEquals(parsedNode.getSourceKey(), stored.getSourceKey());
        assertEquals("n1", snapshot.getActiveNodeId());
        Subscription storedSub = snapshot.getSubscriptions().get(0);
        assertEquals(100L, storedSub.getUpdatedAt());
        assertEquals("旧错误", storedSub.getLastError());

        NodeStore reloaded = new NodeStore(nodesFile);
        reloaded.load();
        assertEquals("旧节点", reloaded.snapshot().getNodes().get(0).getName());
        assertEquals("old-sni.example.com", reloaded.snapshot().getNodes().get(0).getSni());
        assertEquals("n1", reloaded.snapshot().getActiveNodeId());
        assertEquals(100L, reloaded.snapshot().getSubscriptions().get(0).getUpdatedAt());
    }

    @Test
    public void testRefreshMissingSubscriptionRejected() throws IOException {
        try {
            service.refreshSubscription("missing");
            fail("刷新不存在的订阅应抛出 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("订阅不存在"));
        }
        assertTrue(fetcher.fetchedUrls.isEmpty());
    }

    // ---------------------------------------------------------------- delete

    @Test
    public void testDeleteNonActiveSubscriptionRemovesItsNodesAndRecord() throws IOException {
        String url1 = "https://sub.example.com/d1";
        String url2 = "https://sub.example.com/d2";
        String content1 = VLESS_REALITY_LINK + "\n" + VLESS_WS_LINK;
        fetcher.contents.put(url1, content1);
        fetcher.contents.put(url2, HY2_LINK);
        ParsedSubscription parsed1 = PARSER.parse(content1);
        ParsedSubscription parsed2 = PARSER.parse(HY2_LINK);
        SubscriptionService.ImportResult s1 = service.importSubscription(
                "S1", url1, keysOf(parsed1), false, null);
        SubscriptionService.ImportResult s2 = service.importSubscription(
                "S2", url2, keysOf(parsed2), false, null);
        switcher.calls.clear();

        service.deleteSubscription(s1.getSubscriptionId());

        assertTrue(switcher.calls.isEmpty());
        NodeCatalog snapshot = store.snapshot();
        assertEquals(1, snapshot.getSubscriptions().size());
        assertEquals(s2.getSubscriptionId(), snapshot.getSubscriptions().get(0).getId());
        assertEquals(1, snapshot.getNodes().size());
        assertEquals("JP Hy2", snapshot.getNodes().get(0).getName());
        assertEquals(NativeNode.NATIVE_ID, snapshot.getActiveNodeId());
    }

    @Test
    public void testDeleteActiveSubscriptionSwitchesNativeBeforeRemoving() throws IOException {
        String url = "https://sub.example.com/delete-active";
        String content = VLESS_REALITY_LINK + "\n" + VLESS_WS_LINK;
        fetcher.contents.put(url, content);
        ParsedSubscription parsed = PARSER.parse(content);
        SubscriptionService.ImportResult imported = service.importSubscription(
                "S1", url, keysOf(parsed), false, null);
        ProxyNode active = findByName(store.snapshot(), "JP Reality");
        assertNotNull(active);
        nodeService.switchActive(active.getId());
        switcher.calls.clear();

        service.deleteSubscription(imported.getSubscriptionId());

        assertEquals(Collections.singletonList("activateNative"), switcher.calls);
        assertEquals("切换 native 时订阅与节点尚未删除",
                active.getId(), switcher.activeAtActivateNative.get(0));
        assertEquals(Integer.valueOf(2), switcher.nodeCountAtActivateNative.get(0));
        NodeCatalog snapshot = store.snapshot();
        assertEquals(NativeNode.NATIVE_ID, snapshot.getActiveNodeId());
        assertTrue(snapshot.getNodes().isEmpty());
        assertTrue(snapshot.getSubscriptions().isEmpty());
    }

    @Test
    public void testDeleteActiveSubscriptionSwitchFailureKeepsSubscription() throws IOException {
        String url = "https://sub.example.com/delete-fail";
        String content = VLESS_REALITY_LINK + "\n" + VLESS_WS_LINK;
        fetcher.contents.put(url, content);
        ParsedSubscription parsed = PARSER.parse(content);
        SubscriptionService.ImportResult imported = service.importSubscription(
                "S1", url, keysOf(parsed), false, null);
        ProxyNode active = findByName(store.snapshot(), "JP Reality");
        assertNotNull(active);
        nodeService.switchActive(active.getId());
        switcher.calls.clear();
        switcher.activateNativeFailure = new IOException("停止内核失败");

        try {
            service.deleteSubscription(imported.getSubscriptionId());
            fail("切换原生失败应抛出 IOException");
        } catch (IOException expected) {
            assertEquals("停止内核失败", expected.getMessage());
        }

        assertEquals(Collections.singletonList("activateNative"), switcher.calls);
        NodeCatalog snapshot = store.snapshot();
        assertEquals(active.getId(), snapshot.getActiveNodeId());
        assertEquals(2, snapshot.getNodes().size());
        assertEquals(1, snapshot.getSubscriptions().size());
        assertEquals(imported.getSubscriptionId(), snapshot.getSubscriptions().get(0).getId());

        NodeStore reloaded = new NodeStore(nodesFile);
        reloaded.load();
        assertEquals(2, reloaded.snapshot().getNodes().size());
        assertEquals(1, reloaded.snapshot().getSubscriptions().size());
        assertEquals(active.getId(), reloaded.snapshot().getActiveNodeId());
    }

    @Test
    public void testDeleteMissingSubscriptionRejected() throws IOException {
        try {
            service.deleteSubscription("missing");
            fail("删除不存在的订阅应抛出 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("订阅不存在"));
        }
        try {
            service.deleteSubscription("  ");
            fail("空订阅 id 应被拒绝");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("不能为空"));
        }
    }

    // ---------------------------------------------------------------- HTTP fetcher

    @Test
    public void testHttpSubscriptionFetcherUsesGeoDownloaderSettingsAndMaxBytes() throws IOException {
        RecordingGeoDownloader downloader = new RecordingGeoDownloader();
        String content = "# 中文注释\n" + VLESS_REALITY_LINK + "\n" + HY2_LINK;
        downloader.payload = content.getBytes(StandardCharsets.UTF_8);
        Path settingsFile = tempFolder.getRoot().toPath().resolve("geo-settings.yml");
        GeoDownloadSettingsStore settingsStore = new GeoDownloadSettingsStore(settingsFile);
        GeoDownloadSettings settings = new GeoDownloadSettings(GeoDownloadSettings.Mode.CUSTOM_HTTP,
                "http://127.0.0.1:7890", "user", "pass");
        settingsStore.save(settings);

        HttpSubscriptionFetcher subscriptionFetcher = new HttpSubscriptionFetcher(downloader, settingsStore);
        String result = subscriptionFetcher.fetch("https://sub.example.com/feed?token=secret");

        assertEquals("https://sub.example.com/feed?token=secret", downloader.url);
        assertEquals(5 * 1024 * 1024, downloader.maxBytes);
        assertSame(settingsStore.current(), downloader.settings);
        assertEquals(content, result);
    }

    @Test
    public void testHttpSubscriptionFetcherPropagatesDownloadFailure() throws IOException {
        RecordingGeoDownloader downloader = new RecordingGeoDownloader();
        downloader.failure = new IOException("下载失败，HTTP 状态码: 404");
        GeoDownloadSettingsStore settingsStore = new GeoDownloadSettingsStore(
                tempFolder.getRoot().toPath().resolve("geo-settings-2.yml"));
        HttpSubscriptionFetcher subscriptionFetcher = new HttpSubscriptionFetcher(downloader, settingsStore);

        try {
            subscriptionFetcher.fetch("https://sub.example.com/feed");
            fail("下载失败应抛出 IOException");
        } catch (IOException expected) {
            assertEquals("下载失败，HTTP 状态码: 404", expected.getMessage());
        }
        assertEquals(5 * 1024 * 1024, downloader.maxBytes);
        assertSame(settingsStore.current(), downloader.settings);
    }

    @Test
    public void testHttpSubscriptionFetcherRejectsMalformedAndNonHttpUrlsWithoutEchoingToken() throws IOException {
        RecordingGeoDownloader downloader = new RecordingGeoDownloader();
        GeoDownloadSettingsStore settingsStore = new GeoDownloadSettingsStore(
                tempFolder.getRoot().toPath().resolve("geo-settings-3.yml"));
        HttpSubscriptionFetcher subscriptionFetcher = new HttpSubscriptionFetcher(downloader, settingsStore);
        String token = "secret-token-123";
        String[] badUrls = {
                "not a valid url?token=" + token,
                "https://sub.example.com/bad path?token=" + token,
                "file:///tmp/sub?token=" + token,
                "ftp://sub.example.com/sub?token=" + token,
                "https:///missing-host?token=" + token,
                "http://user:pass@?token=" + token
        };
        for (String badUrl : badUrls) {
            try {
                subscriptionFetcher.fetch(badUrl);
                fail("非法订阅链接应被拒绝");
            } catch (IllegalArgumentException expected) {
                assertEquals("订阅链接格式无效", expected.getMessage());
                assertFalse(expected.getMessage().contains(token));
                assertFalse(expected.getMessage().contains("sub.example.com"));
            }
        }
        assertNull("非法链接不应触发下载", downloader.url);
    }

    @Test
    public void testHttpSubscriptionFetcherSanitizesDownloaderErrorsAndRejectsEmptyData() throws IOException {
        RecordingGeoDownloader downloader = new RecordingGeoDownloader();
        GeoDownloadSettingsStore settingsStore = new GeoDownloadSettingsStore(
                tempFolder.getRoot().toPath().resolve("geo-settings-4.yml"));
        HttpSubscriptionFetcher subscriptionFetcher = new HttpSubscriptionFetcher(downloader, settingsStore);
        String url = "https://sub.example.com/feed?token=secret-token";

        downloader.failure = new MalformedURLException("no protocol: " + url);
        try {
            subscriptionFetcher.fetch(url);
            fail("MalformedURLException 应转换");
        } catch (IOException expected) {
            assertEquals("订阅链接格式无效", expected.getMessage());
            assertFalse(expected.getMessage().contains("secret-token"));
        }

        downloader.failure = null;
        downloader.runtimeFailure = new ClassCastException("cannot cast " + url);
        try {
            subscriptionFetcher.fetch(url);
            fail("ClassCastException 应转换");
        } catch (IOException expected) {
            assertEquals("订阅链接格式无效", expected.getMessage());
            assertFalse(expected.getMessage().contains("secret-token"));
        }

        downloader.runtimeFailure = null;
        downloader.payload = new byte[0];
        try {
            subscriptionFetcher.fetch(url);
            fail("空响应应被拒绝");
        } catch (IOException expected) {
            assertEquals("订阅内容为空", expected.getMessage());
        }

        downloader.payload = null;
        try {
            subscriptionFetcher.fetch(url);
            fail("空响应应被拒绝");
        } catch (IOException expected) {
            assertEquals("订阅内容为空", expected.getMessage());
        }
    }

    // ---------------------------------------------------------------- helpers

    private void seed(List<ProxyNode> nodes, List<Subscription> subscriptions, String activeNodeId)
            throws IOException {
        store.save(new NodeCatalog(nodes, subscriptions, activeNodeId));
    }

    private static List<String> keysOf(ParsedSubscription parsed) {
        List<String> keys = new ArrayList<String>();
        for (ProxyNode node : parsed.getNodes()) {
            keys.add(node.getSourceKey());
        }
        return keys;
    }

    private static ProxyNode findByName(NodeCatalog catalog, String name) {
        for (ProxyNode node : catalog.getNodes()) {
            if (name.equals(node.getName())) {
                return node;
            }
        }
        return null;
    }

    private static ProxyNode findById(NodeCatalog catalog, String id) {
        for (ProxyNode node : catalog.getNodes()) {
            if (id.equals(node.getId())) {
                return node;
            }
        }
        return null;
    }

    private static Subscription findSubscription(NodeCatalog catalog, String id) {
        for (Subscription subscription : catalog.getSubscriptions()) {
            if (id.equals(subscription.getId())) {
                return subscription;
            }
        }
        return null;
    }

    private static final class FakeFetcher implements SubscriptionFetcher {

        private final Map<String, String> contents = new HashMap<String, String>();
        private final List<String> fetchedUrls = new ArrayList<String>();
        private IOException failure;

        @Override
        public String fetch(String url) throws IOException {
            fetchedUrls.add(url);
            if (failure != null) {
                throw failure;
            }
            if (!contents.containsKey(url)) {
                throw new IOException("未配置的订阅地址");
            }
            return contents.get(url);
        }
    }

    private static final class RecordingGeoDownloader implements GeoDownloader {

        private String url;
        private int maxBytes;
        private GeoDownloadSettings settings;
        private byte[] payload;
        private IOException failure;
        private RuntimeException runtimeFailure;

        @Override
        public byte[] download(String url, int maxBytes) throws IOException {
            return download(url, maxBytes, null);
        }

        @Override
        public byte[] download(String url, int maxBytes, GeoDownloadSettings settings) throws IOException {
            this.url = url;
            this.maxBytes = maxBytes;
            this.settings = settings;
            if (failure != null) {
                throw failure;
            }
            if (runtimeFailure != null) {
                throw runtimeFailure;
            }
            return payload;
        }
    }

    /**
     * 记录调用顺序与调用时刻 store 内容的 fake 切换器。
     */
    private final class RecordingSwitcher implements ActiveNodeSwitcher {

        private final List<String> calls = new ArrayList<String>();
        private final List<ProxyNode> activated = new ArrayList<ProxyNode>();
        private final List<String> storeNameAtActivate = new ArrayList<String>();
        private final List<String> activeAtActivateNative = new ArrayList<String>();
        private final List<Integer> nodeCountAtActivateNative = new ArrayList<Integer>();
        private IOException activateNodeFailure;
        private IOException activateNativeFailure;

        @Override
        public void prepareStartup(ProxyNode activeOrNull) {
            calls.add("prepareStartup");
        }

        @Override
        public void activateNative() throws IOException {
            calls.add("activateNative");
            NodeCatalog snapshot = store.snapshot();
            activeAtActivateNative.add(snapshot.getActiveNodeId());
            nodeCountAtActivateNative.add(snapshot.getNodes().size());
            if (activateNativeFailure != null) {
                throw activateNativeFailure;
            }
        }

        @Override
        public void activateNode(ProxyNode node) throws IOException {
            calls.add("activateNode");
            activated.add(node);
            NodeCatalog snapshot = store.snapshot();
            ProxyNode stored = findById(snapshot, node.getId());
            storeNameAtActivate.add(stored == null ? null : stored.getName());
            if (activateNodeFailure != null) {
                throw activateNodeFailure;
            }
        }
    }
}
