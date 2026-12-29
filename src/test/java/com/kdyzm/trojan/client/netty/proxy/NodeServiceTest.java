package com.kdyzm.trojan.client.netty.proxy;

import com.kdyzm.trojan.client.netty.outbound.ActiveNodeSwitcher;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.singbox.CoreStatus;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * NodeService 节点 CRUD、原生节点保护、事务式切换与启动初始化测试。
 */
public class NodeServiceTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private Path nodesFile;
    private NodeStore store;
    private RecordingSwitcher switcher;
    private ConfigProperties properties;
    private NodeService service;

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
        service = new NodeService(store, switcher, properties);
    }

    @Test
    public void testCatalogContainsNativeNodeStoreNodesActiveAndCoreStatus() throws IOException {
        ProxyNode node = vless("n1", "JP 节点");
        Subscription subscription = new Subscription("sub-1", "订阅 A",
                "https://sub.example.com/link?token=secret", 123456L, null);
        seed(Collections.singletonList(node), Collections.singletonList(subscription), "n1");

        NodeCatalogView view = service.catalog();

        ProxyNode nativeNode = view.getNativeNode();
        assertEquals(NativeNode.NATIVE_ID, nativeNode.getId());
        assertEquals("原生 Trojan", nativeNode.getName());
        assertEquals(ProtocolType.TROJAN, nativeNode.getProtocol());
        assertEquals(NodeSource.NATIVE, nativeNode.getSource());
        assertEquals("trojan.example.com", nativeNode.getServer());
        assertEquals(443, nativeNode.getPort());
        assertEquals("s3cr3t-password", nativeNode.getPassword());

        assertNotNull(view.getCatalog());
        assertEquals(1, view.getCatalog().getNodes().size());
        assertEquals("n1", view.getCatalog().getNodes().get(0).getId());
        assertEquals(1, view.getCatalog().getSubscriptions().size());
        assertEquals("n1", view.getCatalog().getActiveNodeId());

        assertSame(switcher.coreStatus, view.getCore());
        assertEquals(CoreStatus.State.RUNNING, view.getCore().getState());
        assertEquals(Integer.valueOf(18080), view.getCore().getLocalPort());
        assertTrue("catalog() 不应触发切换", switcher.calls.isEmpty());
    }

    @Test
    public void testCatalogDefaultCoreStatusIsNotRequired() {
        ActiveNodeSwitcher minimalSwitcher = new ActiveNodeSwitcher() {
            @Override
            public void prepareStartup(ProxyNode activeOrNull) {
            }

            @Override
            public void activateNative() {
            }

            @Override
            public void activateNode(ProxyNode node) {
            }
        };
        NodeService minimalService = new NodeService(store, minimalSwitcher, properties);

        NodeCatalogView view = minimalService.catalog();

        assertNotNull(view.getCore());
        assertEquals(CoreStatus.State.NOT_REQUIRED, view.getCore().getState());
        assertEquals(NativeNode.NATIVE_ID, view.getCatalog().getActiveNodeId());
        assertTrue(view.getCatalog().getNodes().isEmpty());
    }

    @Test
    public void testCreateNodeValidationFailureDoesNotPersist() throws IOException {
        ProxyNode invalid = ProxyNode.builder()
                .id("bad").name("无效节点").protocol(ProtocolType.VLESS)
                .server("jp.example.com").port(443).uuid("").build();

        try {
            service.createNode(invalid);
            fail("校验失败应抛出 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("uuid"));
        }

        assertTrue(store.snapshot().getNodes().isEmpty());
        assertFalse("校验失败不应写入 nodes.yml", Files.exists(nodesFile));
        assertTrue(switcher.calls.isEmpty());
    }

    @Test
    public void testCreateNodeGeneratesIdForcesManualAndClearsSubscriptionFields() throws IOException {
        ProxyNode draft = ProxyNode.builder()
                .name("手动节点").protocol(ProtocolType.VLESS).server("jp.example.com").port(443)
                .source(NodeSource.SUBSCRIPTION).subscriptionId("sub-1").sourceKey("key-1")
                .uuid("11111111-1111-1111-1111-111111111111")
                .build();

        service.createNode(draft);

        NodeCatalog snapshot = store.snapshot();
        assertEquals(1, snapshot.getNodes().size());
        ProxyNode saved = snapshot.getNodes().get(0);
        assertNotNull(saved.getId());
        UUID.fromString(saved.getId());
        assertEquals("手动节点", saved.getName());
        assertEquals(NodeSource.MANUAL, saved.getSource());
        assertNull(saved.getSubscriptionId());
        assertNull(saved.getSourceKey());
        assertEquals(NativeNode.NATIVE_ID, snapshot.getActiveNodeId());
        assertTrue("新增节点不应切换 active", switcher.calls.isEmpty());

        NodeStore reloaded = new NodeStore(nodesFile);
        reloaded.load();
        assertEquals(1, reloaded.snapshot().getNodes().size());
        assertEquals(saved.getId(), reloaded.snapshot().getNodes().get(0).getId());
        assertEquals(NodeSource.MANUAL, reloaded.snapshot().getNodes().get(0).getSource());
    }

    @Test
    public void testCreateNodeRejectsUnsafeAndReservedIds() throws IOException {
        String[] invalidIds = {"a/b", "a\\b", "..", "x..y", "active", "core", "subscriptions"};
        for (String id : invalidIds) {
            try {
                service.createNode(vless(id, "非法 id 节点"));
                fail("应拒绝非法节点 id: " + id);
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
                assertTrue("异常消息应说明节点 id 问题，实际为: " + expected.getMessage(),
                        expected.getMessage().contains("id"));
            }
        }

        assertTrue(store.snapshot().getNodes().isEmpty());
        assertFalse("非法 id 不应写入 nodes.yml", Files.exists(nodesFile));
        assertTrue(switcher.calls.isEmpty());
    }

    @Test
    public void testCreateNodeRejectsNativeIdAndDuplicateId() throws IOException {
        try {
            service.createNode(vless(NativeNode.NATIVE_ID, "原生"));
            fail("原生节点 id 不允许创建");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("原生"));
        }
        assertTrue(store.snapshot().getNodes().isEmpty());

        service.createNode(vless("n1", "节点一"));
        try {
            service.createNode(vless("n1", "重复 id"));
            fail("重复节点 id 应被拒绝");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("已存在"));
        }
        assertEquals(1, store.snapshot().getNodes().size());
    }

    @Test
    public void testUpdateActiveNodeActivatesOutboundBeforeSavingStore() throws IOException {
        ProxyNode oldNode = vless("n1", "旧名称");
        seed(Collections.singletonList(oldNode), Collections.<Subscription>emptyList(), "n1");
        ProxyNode updated = oldNode.toBuilder().name("新名称").server("new.example.com").build();

        service.updateNode(updated);

        assertEquals(Collections.singletonList("activateNode"), switcher.calls);
        assertEquals("旧名称", switcher.storeNodeNamesAtActivate.get(0));
        assertEquals("n1", switcher.storeActiveAtActivate.get(0));
        assertEquals("新名称", switcher.activated.get(0).getName());
        assertEquals("n1", switcher.activated.get(0).getId());

        NodeCatalog snapshot = store.snapshot();
        assertEquals(1, snapshot.getNodes().size());
        assertEquals("新名称", snapshot.getNodes().get(0).getName());
        assertEquals("new.example.com", snapshot.getNodes().get(0).getServer());
        assertEquals("n1", snapshot.getActiveNodeId());
    }

    @Test
    public void testUpdateActiveNodeFailureKeepsStoreUnchanged() throws IOException {
        ProxyNode oldNode = vless("n1", "旧名称");
        seed(Collections.singletonList(oldNode), Collections.<Subscription>emptyList(), "n1");
        switcher.activateNodeFailure = new IOException("sing-box 启动失败");
        ProxyNode updated = oldNode.toBuilder().name("新名称").build();

        try {
            service.updateNode(updated);
            fail("激活失败应抛出 IOException");
        } catch (IOException expected) {
            assertEquals("sing-box 启动失败", expected.getMessage());
        }

        assertEquals("activateNode 调用时 store 应仍是旧值", "旧名称", switcher.storeNodeNamesAtActivate.get(0));
        assertEquals("旧名称", store.snapshot().getNodes().get(0).getName());
        assertEquals("n1", store.snapshot().getActiveNodeId());

        NodeStore reloaded = new NodeStore(nodesFile);
        reloaded.load();
        assertEquals("旧名称", reloaded.snapshot().getNodes().get(0).getName());
        assertEquals("n1", reloaded.snapshot().getActiveNodeId());
    }

    @Test
    public void testUpdateNonActiveNodeDoesNotCallSwitcherAndPreservesSource() throws IOException {
        ProxyNode activeNode = vless("n1", "Active");
        ProxyNode subscriptionNode = vless("n2", "订阅节点").toBuilder()
                .source(NodeSource.SUBSCRIPTION).subscriptionId("sub-1").sourceKey("key-2").build();
        seed(Arrays.asList(activeNode, subscriptionNode),
                Collections.singletonList(new Subscription("sub-1", "S", "https://s.example.com", 1L, null)),
                "n1");
        ProxyNode updated = subscriptionNode.toBuilder()
                .name("已编辑").source(NodeSource.MANUAL).subscriptionId(null).sourceKey(null).build();

        service.updateNode(updated);

        assertTrue("编辑非 active 节点不应调用 switcher", switcher.calls.isEmpty());
        ProxyNode stored = find(store.snapshot(), "n2");
        assertNotNull(stored);
        assertEquals("已编辑", stored.getName());
        assertEquals("手动编辑不改变来源", NodeSource.SUBSCRIPTION, stored.getSource());
        assertEquals("sub-1", stored.getSubscriptionId());
        assertEquals("key-2", stored.getSourceKey());
        assertEquals("n1", store.snapshot().getActiveNodeId());
        assertEquals(2, store.snapshot().getNodes().size());
        assertEquals("Active", find(store.snapshot(), "n1").getName());
    }

    @Test
    public void testUpdateValidatesNativeAndExistence() throws IOException {
        try {
            service.updateNode(vless(NativeNode.NATIVE_ID, "原生"));
            fail("原生节点不可编辑");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("原生"));
        }
        try {
            service.updateNode(vless("missing", "不存在"));
            fail("不存在的节点不可编辑");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("不存在"));
        }
        assertTrue(switcher.calls.isEmpty());
    }

    @Test
    public void testDeleteNativeNodeRejectedWithExactMessage() throws IOException {
        try {
            service.deleteNode(NativeNode.NATIVE_ID);
            fail("原生节点不可删除");
        } catch (IllegalArgumentException expected) {
            assertEquals("原生节点由 config.yml 管理，不能删除", expected.getMessage());
        }
        assertTrue(switcher.calls.isEmpty());
    }

    @Test
    public void testDeleteActiveNonNativeNodeRejected() throws IOException {
        ProxyNode node = vless("n1", "Active");
        seed(Collections.singletonList(node), Collections.<Subscription>emptyList(), "n1");

        try {
            service.deleteNode("n1");
            fail("删除当前激活节点应抛 IllegalStateException");
        } catch (IllegalStateException expected) {
            assertEquals("请先切换当前节点", expected.getMessage());
        }

        assertEquals(1, store.snapshot().getNodes().size());
        assertEquals("n1", store.snapshot().getActiveNodeId());
        assertTrue(switcher.calls.isEmpty());
    }

    @Test
    public void testDeleteNonActiveNodeSucceeds() throws IOException {
        ProxyNode activeNode = vless("n1", "Active");
        ProxyNode other = vless("n2", "Other");
        seed(Arrays.asList(activeNode, other), Collections.<Subscription>emptyList(), "n1");

        service.deleteNode("n2");

        assertNull(find(store.snapshot(), "n2"));
        assertNotNull(find(store.snapshot(), "n1"));
        assertEquals("n1", store.snapshot().getActiveNodeId());
        assertEquals(1, store.snapshot().getNodes().size());
        assertTrue(switcher.calls.isEmpty());

        NodeStore reloaded = new NodeStore(nodesFile);
        reloaded.load();
        assertEquals(1, reloaded.snapshot().getNodes().size());
        assertNull(find(reloaded.snapshot(), "n2"));
    }

    @Test
    public void testDeleteMissingNodeRejected() throws IOException {
        try {
            service.deleteNode("missing");
            fail("删除不存在的节点应抛 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("不存在"));
        }
    }

    @Test
    public void testSwitchActiveToNativeCallsActivateNativeAndSavesActive() throws IOException {
        ProxyNode node = vless("n1", "JP");
        seed(Collections.singletonList(node), Collections.<Subscription>emptyList(), "n1");

        service.switchActive(NativeNode.NATIVE_ID);

        assertEquals(Collections.singletonList("activateNative"), switcher.calls);
        assertEquals(NativeNode.NATIVE_ID, store.snapshot().getActiveNodeId());
        assertEquals(1, store.snapshot().getNodes().size());
    }

    @Test
    public void testSwitchActiveToNativeFailureKeepsActiveUnchanged() throws IOException {
        ProxyNode node = vless("n1", "JP");
        seed(Collections.singletonList(node), Collections.<Subscription>emptyList(), "n1");
        switcher.activateNativeFailure = new IOException("停止内核失败");

        try {
            service.switchActive(NativeNode.NATIVE_ID);
            fail("切换原生失败应抛出 IOException");
        } catch (IOException expected) {
            assertEquals("停止内核失败", expected.getMessage());
        }

        assertEquals("n1", store.snapshot().getActiveNodeId());
        assertEquals("JP", find(store.snapshot(), "n1").getName());
    }

    @Test
    public void testSwitchActiveToNodeActivatesBeforeSavingActive() throws IOException {
        ProxyNode n1 = vless("n1", "Node1");
        ProxyNode n2 = vless("n2", "Node2");
        seed(Arrays.asList(n1, n2), Collections.<Subscription>emptyList(), NativeNode.NATIVE_ID);

        service.switchActive("n2");

        assertEquals(Collections.singletonList("activateNode"), switcher.calls);
        assertEquals("Node2", switcher.activated.get(0).getName());
        assertEquals("保存 active 前 store 仍为原值", NativeNode.NATIVE_ID,
                switcher.storeActiveAtActivate.get(0));
        assertEquals("n2", store.snapshot().getActiveNodeId());
        assertEquals(2, store.snapshot().getNodes().size());
    }

    @Test
    public void testSwitchActiveFailureKeepsActiveUnchanged() throws IOException {
        ProxyNode n1 = vless("n1", "Node1");
        ProxyNode n2 = vless("n2", "Node2");
        seed(Arrays.asList(n1, n2), Collections.<Subscription>emptyList(), "n1");
        switcher.activateNodeFailure = new IOException("内核启动失败");

        try {
            service.switchActive("n2");
            fail("切换失败应抛出 IOException");
        } catch (IOException expected) {
            assertEquals("内核启动失败", expected.getMessage());
        }

        assertEquals("n1", store.snapshot().getActiveNodeId());
        assertEquals("Node1", find(store.snapshot(), "n1").getName());
        assertEquals(2, store.snapshot().getNodes().size());
    }

    @Test
    public void testSwitchActiveToMissingNodeRejected() throws IOException {
        try {
            service.switchActive("missing");
            fail("切换到不存在的节点应抛 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("不存在"));
        }
        assertTrue(switcher.calls.isEmpty());
    }

    @Test
    public void testActivateNodeOutboundOnlyCallsSwitcher() throws IOException {
        ProxyNode n1 = vless("n1", "Node1");
        seed(Collections.singletonList(n1), Collections.<Subscription>emptyList(), NativeNode.NATIVE_ID);
        ProxyNode n2 = vless("n2", "Node2");

        service.activateNodeOutbound(n2);

        assertEquals(Collections.singletonList("activateNode"), switcher.calls);
        assertSame(n2, switcher.activated.get(0));
        assertEquals(NativeNode.NATIVE_ID, store.snapshot().getActiveNodeId());
        assertEquals(1, store.snapshot().getNodes().size());
    }

    @Test
    public void testActivateNativeOutboundOnlyCallsSwitcher() throws IOException {
        ProxyNode n1 = vless("n1", "Node1");
        seed(Collections.singletonList(n1), Collections.<Subscription>emptyList(), "n1");

        service.activateNativeOutbound();

        assertEquals(Collections.singletonList("activateNative"), switcher.calls);
        assertEquals("n1", store.snapshot().getActiveNodeId());
        assertEquals(1, store.snapshot().getNodes().size());
    }

    @Test
    public void testInitializeActiveNativeCallsActivateNativeOnly() throws IOException {
        ProxyNode n1 = vless("n1", "Node1");
        seed(Collections.singletonList(n1), Collections.<Subscription>emptyList(), NativeNode.NATIVE_ID);

        service.initializeActive();

        assertEquals(Collections.singletonList("activateNative"), switcher.calls);
        assertTrue(switcher.prepared.isEmpty());
        assertTrue(switcher.activated.isEmpty());
    }

    @Test
    public void testInitializeActiveSingBoxPreparesThenActivates() throws IOException {
        ProxyNode n1 = vless("n1", "JP 节点");
        seed(Collections.singletonList(n1), Collections.<Subscription>emptyList(), "n1");

        service.initializeActive();

        assertEquals(Arrays.asList("prepareStartup", "activateNode"), switcher.calls);
        assertSame(n1, switcher.prepared.get(0));
        assertSame(n1, switcher.activated.get(0));
        assertEquals("n1", store.snapshot().getActiveNodeId());
    }

    @Test
    public void testInitializeActiveSingBoxFailureDoesNotThrowAndKeepsStore() throws IOException {
        ProxyNode n1 = vless("n1", "JP 节点");
        seed(Collections.singletonList(n1), Collections.<Subscription>emptyList(), "n1");
        switcher.activateNodeFailure = new IOException("sing-box 内核不可用");

        service.initializeActive();

        assertEquals(Arrays.asList("prepareStartup", "activateNode"), switcher.calls);
        assertSame(n1, switcher.prepared.get(0));
        assertEquals("n1", store.snapshot().getActiveNodeId());
        assertEquals("JP 节点", store.snapshot().getNodes().get(0).getName());
    }

    private void seed(List<ProxyNode> nodes, List<Subscription> subscriptions, String activeNodeId)
            throws IOException {
        store.save(new NodeCatalog(nodes, subscriptions, activeNodeId));
    }

    private static ProxyNode vless(String id, String name) {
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

    private static ProxyNode find(NodeCatalog catalog, String id) {
        for (ProxyNode node : catalog.getNodes()) {
            if (id.equals(node.getId())) {
                return node;
            }
        }
        return null;
    }

    /**
     * 记录调用顺序与调用时刻 store 内容的 fake 切换器。
     */
    private final class RecordingSwitcher implements ActiveNodeSwitcher {

        private final List<String> calls = new ArrayList<String>();
        private final List<ProxyNode> prepared = new ArrayList<ProxyNode>();
        private final List<ProxyNode> activated = new ArrayList<ProxyNode>();
        private final List<String> storeNodeNamesAtActivate = new ArrayList<String>();
        private final List<String> storeActiveAtActivate = new ArrayList<String>();
        private IOException activateNodeFailure;
        private IOException activateNativeFailure;
        private final CoreStatus coreStatus = new CoreStatus(CoreStatus.State.RUNNING, "windows-amd64",
                "C:/sing-box.exe", "1.14.12", null, 18080);

        @Override
        public void prepareStartup(ProxyNode activeOrNull) {
            calls.add("prepareStartup");
            prepared.add(activeOrNull);
        }

        @Override
        public void activateNative() throws IOException {
            calls.add("activateNative");
            if (activateNativeFailure != null) {
                throw activateNativeFailure;
            }
        }

        @Override
        public void activateNode(ProxyNode node) throws IOException {
            calls.add("activateNode");
            activated.add(node);
            NodeCatalog snapshot = store.snapshot();
            storeActiveAtActivate.add(snapshot.getActiveNodeId());
            ProxyNode stored = find(snapshot, node.getId());
            storeNodeNamesAtActivate.add(stored == null ? null : stored.getName());
            if (activateNodeFailure != null) {
                throw activateNodeFailure;
            }
        }

        @Override
        public CoreStatus coreStatus() {
            return coreStatus;
        }
    }
}
