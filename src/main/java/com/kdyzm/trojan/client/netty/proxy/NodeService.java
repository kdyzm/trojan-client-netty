package com.kdyzm.trojan.client.netty.proxy;

import com.kdyzm.trojan.client.netty.outbound.ActiveNodeSwitcher;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.singbox.CoreStatus;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 节点管理服务：节点 CRUD、当前激活节点切换与启动初始化。
 * 写操作串行化；涉及当前 sing-box 节点的变更先通过 ActiveNodeSwitcher 完成事务式切换，
 * 成功后再写入 NodeStore，失败保持原节点数据与 activeNodeId 不变。
 */
@Slf4j
public class NodeService {

    /** 与管理 API 路由段冲突的保留节点 id */
    private static final Set<String> RESERVED_NODE_IDS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("active", "core", "subscriptions")));

    private final NodeStore store;

    private final ActiveNodeSwitcher switcher;

    private final ConfigProperties properties;

    public NodeService(NodeStore store, ActiveNodeSwitcher switcher, ConfigProperties properties) {
        if (store == null) {
            throw new IllegalArgumentException("节点存储不能为空");
        }
        if (switcher == null) {
            throw new IllegalArgumentException("节点切换器不能为空");
        }
        if (properties == null) {
            throw new IllegalArgumentException("配置不能为空");
        }
        this.store = store;
        this.switcher = switcher;
        this.properties = properties;
    }

    /**
     * 返回节点管理视图：原生虚拟节点、store 快照与内核状态；不修改 store。
     */
    public NodeCatalogView catalog() {
        NodeCatalog snapshot = store.snapshot();
        ProxyNode nativeNode = NativeNode.fromConfig(properties);
        return new NodeCatalogView(nativeNode, snapshot, currentCoreStatus());
    }

    /**
     * 手动新增节点：缺省生成 UUID id，来源强制为 MANUAL 并清空订阅关联字段；
     * 校验通过后落盘，不切换当前激活节点。
     */
    public synchronized void createNode(ProxyNode draft) throws IOException {
        if (draft == null) {
            throw new IllegalArgumentException("节点不能为空");
        }
        String id = trimToNull(draft.getId());
        if (id == null) {
            id = UUID.randomUUID().toString();
        }
        if (NativeNode.NATIVE_ID.equals(id)) {
            throw new IllegalArgumentException("原生节点 id 不能用于自定义节点");
        }
        validateNewNodeId(id);
        NodeCatalog snapshot = store.snapshot();
        if (indexOf(snapshot.getNodes(), id) >= 0) {
            throw new IllegalArgumentException("节点 id 已存在: " + id);
        }
        ProxyNode manualNode = draft.toBuilder()
                .id(id)
                .source(NodeSource.MANUAL)
                .subscriptionId(null)
                .sourceKey(null)
                .build();
        ProtocolValidator.validate(manualNode);
        List<ProxyNode> nodes = new ArrayList<ProxyNode>(snapshot.getNodes());
        nodes.add(manualNode);
        save(snapshot, nodes, snapshot.getActiveNodeId());
    }

    /**
     * 编辑节点：保留原 source/subscriptionId/sourceKey；若为当前激活节点，
     * 先由 switcher 完成出站切换（成功后才写入 store），非激活节点只落盘。
     */
    public synchronized void updateNode(ProxyNode updated) throws IOException {
        if (updated == null) {
            throw new IllegalArgumentException("节点不能为空");
        }
        String id = trimToNull(updated.getId());
        if (id == null) {
            throw new IllegalArgumentException("节点 id 不能为空");
        }
        if (NativeNode.NATIVE_ID.equals(id)) {
            throw new IllegalArgumentException("原生节点由 config.yml 管理，不能修改");
        }
        NodeCatalog snapshot = store.snapshot();
        int index = indexOf(snapshot.getNodes(), id);
        if (index < 0) {
            throw new IllegalArgumentException("节点不存在: " + id);
        }
        ProxyNode existing = snapshot.getNodes().get(index);
        NodeSource source = existing.getSource() == null ? NodeSource.MANUAL : existing.getSource();
        ProxyNode effective = updated.toBuilder()
                .id(id)
                .source(source)
                .subscriptionId(existing.getSubscriptionId())
                .sourceKey(existing.getSourceKey())
                .build();
        ProtocolValidator.validate(effective);

        List<ProxyNode> nodes = new ArrayList<ProxyNode>(snapshot.getNodes());
        nodes.set(index, effective);
        String activeNodeId = snapshot.getActiveNodeId();
        if (id.equals(activeNodeId)) {
            switcher.activateNode(effective);
        }
        save(snapshot, nodes, activeNodeId);
    }

    /**
     * 删除节点：原生节点禁止删除；当前激活的非原生节点需先切换；其余从 store 移除。
     */
    public synchronized void deleteNode(String id) throws IOException {
        String normalizedId = trimToNull(id);
        if (NativeNode.NATIVE_ID.equals(normalizedId)) {
            throw new IllegalArgumentException("原生节点由 config.yml 管理，不能删除");
        }
        if (normalizedId == null) {
            throw new IllegalArgumentException("节点 id 不能为空");
        }
        NodeCatalog snapshot = store.snapshot();
        int index = indexOf(snapshot.getNodes(), normalizedId);
        if (index < 0) {
            throw new IllegalArgumentException("节点不存在: " + id);
        }
        if (normalizedId.equals(snapshot.getActiveNodeId())) {
            throw new IllegalStateException("请先切换当前节点");
        }
        List<ProxyNode> nodes = new ArrayList<ProxyNode>(snapshot.getNodes());
        nodes.remove(index);
        save(snapshot, nodes, snapshot.getActiveNodeId());
    }

    /**
     * 切换当前激活节点：先完成出站切换，成功后才保存 activeNodeId；失败不修改 store。
     */
    public synchronized void switchActive(String id) throws IOException {
        String normalizedId = trimToNull(id);
        if (normalizedId == null) {
            throw new IllegalArgumentException("节点 id 不能为空");
        }
        NodeCatalog snapshot = store.snapshot();
        if (NativeNode.NATIVE_ID.equals(normalizedId)) {
            switcher.activateNative();
            save(snapshot, new ArrayList<ProxyNode>(snapshot.getNodes()), NativeNode.NATIVE_ID);
            return;
        }
        ProxyNode node = findNode(snapshot, normalizedId);
        if (node == null) {
            throw new IllegalArgumentException("节点不存在: " + id);
        }
        ProtocolValidator.validate(node);
        switcher.activateNode(node);
        save(snapshot, new ArrayList<ProxyNode>(snapshot.getNodes()), normalizedId);
    }

    /**
     * 只切换出站为指定节点，不修改 store（供事务式保存前使用）。
     */
    public synchronized void activateNodeOutbound(ProxyNode node) throws IOException {
        switcher.activateNode(node);
    }

    /**
     * 只切换出站为原生 Trojan，不修改 store（供事务式保存前使用）。
     */
    public synchronized void activateNativeOutbound() throws IOException {
        switcher.activateNative();
    }

    /**
     * 当前激活节点内容被订阅刷新/重新导入时调用：仅当连接字段变化时触发出站切换并重启内核，
     * 仅名称变化只更新展示名称、不重启内核。
     * 不修改 store，由调用方在切换成功后统一保存。
     */
    synchronized void applyActiveIfChanged(ProxyNode previous, ProxyNode updated) throws IOException {
        if (previous == null || updated == null) {
            return;
        }
        if (SourceKeys.canonical(previous).equals(SourceKeys.canonical(updated))) {
            return;
        }
        switcher.activateNode(updated);
    }

    /**
     * 启动初始化：原生节点直接激活；sing-box 节点先置为启动中占位再尝试启动，
     * 失败仅记录日志不抛出，由调用方在独立线程执行以避免阻塞启动。
     */
    public synchronized void initializeActive() {
        NodeCatalog snapshot = store.snapshot();
        String activeNodeId = snapshot.getActiveNodeId();
        if (activeNodeId == null || NativeNode.NATIVE_ID.equals(activeNodeId)) {
            try {
                switcher.activateNative();
            } catch (Exception e) {
                log.warn("初始化原生 Trojan 出站失败: {}", e.getMessage());
            }
            return;
        }
        ProxyNode active = findNode(snapshot, activeNodeId);
        if (active == null) {
            log.warn("当前激活节点 {} 不存在，回退原生 Trojan 出站", activeNodeId);
            try {
                switcher.activateNative();
            } catch (Exception e) {
                log.warn("初始化原生 Trojan 出站失败: {}", e.getMessage());
            }
            return;
        }
        try {
            switcher.prepareStartup(active);
        } catch (Exception e) {
            log.warn("准备启动 sing-box 节点 {} 失败: {}", activeNodeId, e.getMessage());
        }
        try {
            switcher.activateNode(active);
        } catch (Exception e) {
            log.error("启动当前 sing-box 节点 {} 失败，出站保持不可用: {}", activeNodeId, e.getMessage());
        }
    }

    private CoreStatus currentCoreStatus() {
        try {
            CoreStatus status = switcher.coreStatus();
            if (status != null) {
                return status;
            }
        } catch (RuntimeException e) {
            log.warn("读取 sing-box 内核状态失败: {}", e.getMessage());
        }
        return new CoreStatus(CoreStatus.State.NOT_REQUIRED, null, null, null, null, null);
    }

    private void save(NodeCatalog snapshot, List<ProxyNode> nodes, String activeNodeId) throws IOException {
        store.save(new NodeCatalog(new ArrayList<ProxyNode>(nodes), snapshot.getSubscriptions(), activeNodeId));
    }

    private static ProxyNode findNode(NodeCatalog snapshot, String id) {
        for (ProxyNode node : snapshot.getNodes()) {
            if (id.equals(node.getId())) {
                return node;
            }
        }
        return null;
    }

    private static int indexOf(List<ProxyNode> nodes, String id) {
        for (int i = 0; i < nodes.size(); i++) {
            if (id.equals(nodes.get(i).getId())) {
                return i;
            }
        }
        return -1;
    }

    private static void validateNewNodeId(String id) {
        if (RESERVED_NODE_IDS.contains(id)) {
            throw new IllegalArgumentException("节点 id 为保留标识，不能使用: " + id);
        }
        if (id.indexOf('/') >= 0 || id.indexOf('\\') >= 0 || id.contains("..")) {
            throw new IllegalArgumentException("节点 id 不能包含 /、\\ 或 ..");
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
