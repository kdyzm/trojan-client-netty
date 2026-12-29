package com.kdyzm.trojan.client.netty.proxy;

import com.kdyzm.trojan.client.netty.proxy.SubscriptionPreview.PreviewGroup;
import com.kdyzm.trojan.client.netty.proxy.SubscriptionPreview.PreviewNode;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 订阅服务：拉取解析预览、导入（合并/覆盖）、全量刷新与删除订阅。
 * 写操作假定在单线程执行器上串行调用；涉及当前激活节点时先通过 NodeService/ActiveNodeSwitcher
 * 完成事务式切换，成功后才写入 NodeStore，失败保持原节点数据与 activeNodeId 不变。
 * 日志与异常不输出订阅 URL/token 或节点凭据。
 */
public final class SubscriptionService {

    private static final Pattern NAME_SUFFIX_PATTERN = Pattern.compile("^(.*) #(\\d+)$");

    private final NodeStore store;

    private final NodeService nodeService;

    private final SubscriptionFetcher fetcher;

    private final SubscriptionParser parser;

    public SubscriptionService(NodeStore store, NodeService nodeService,
                               SubscriptionFetcher fetcher, SubscriptionParser parser) {
        if (store == null) {
            throw new IllegalArgumentException("节点存储不能为空");
        }
        if (nodeService == null) {
            throw new IllegalArgumentException("节点服务不能为空");
        }
        if (fetcher == null) {
            throw new IllegalArgumentException("订阅拉取器不能为空");
        }
        if (parser == null) {
            throw new IllegalArgumentException("订阅解析器不能为空");
        }
        this.store = store;
        this.nodeService = nodeService;
        this.fetcher = fetcher;
        this.parser = parser;
    }

    /**
     * 拉取并解析订阅内容，返回预览结果；不修改 store。
     * 解析失败抛出 IllegalArgumentException，拉取失败抛出 IOException。
     */
    public SubscriptionPreview preview(String url) throws IOException {
        String normalizedUrl = requireUrl(url);
        ParsedSubscription parsed = fetchAndParse(normalizedUrl);
        List<ProxyNode> parsedNodes = parsed.getNodes();

        List<PreviewGroup> groups = buildGroups(parsedNodes);
        List<PreviewNode> nodes = new ArrayList<PreviewNode>();
        for (ProxyNode node : parsedNodes) {
            nodes.add(new PreviewNode(node.getSourceKey(), node.getName(), node.getProtocol(),
                    node.getServer(), node.getPort(), summaryOf(node)));
        }
        int supported = parsedNodes.size();
        int total = supported + parsed.getUnsupported().size();
        return new SubscriptionPreview(total, supported, groups, nodes, parsed.getUnsupported());
    }

    /**
     * 拉取解析并导入选中节点。
     * subscriptionId 非空时必须指向已有订阅；否则按 trim 后 URL 精确匹配已有订阅，
     * 匹配则复用其 id/名称/URL，未匹配则新建订阅记录。
     * replaceExisting=false 为合并模式（按 sourceKey 更新，未选中的旧节点保留）；
     * replaceExisting=true 为覆盖模式（移除该订阅原有全部节点后加入选中节点）。
     */
    public ImportResult importSubscription(String name, String url, List<String> nodeKeys,
                                           boolean replaceExisting, String subscriptionId) throws IOException {
        String normalizedUrl = requireUrl(url);
        NodeCatalog snapshot = store.snapshot();
        String requestedSubscriptionId = trimToNull(subscriptionId);
        Subscription existing;
        if (requestedSubscriptionId != null) {
            existing = findSubscription(snapshot, requestedSubscriptionId);
            if (existing == null) {
                throw new IllegalArgumentException("订阅不存在: " + requestedSubscriptionId);
            }
        } else {
            existing = findSubscriptionByUrl(snapshot, normalizedUrl);
        }

        ParsedSubscription parsed = fetchAndParse(normalizedUrl);

        if (nodeKeys == null || nodeKeys.isEmpty()) {
            throw new IllegalArgumentException("请选择要导入的节点");
        }
        Set<String> requestedKeys = new HashSet<String>();
        for (String key : nodeKeys) {
            String trimmedKey = trimToNull(key);
            if (trimmedKey != null) {
                requestedKeys.add(trimmedKey);
            }
        }
        if (requestedKeys.isEmpty()) {
            throw new IllegalArgumentException("请选择要导入的节点");
        }
        List<ProxyNode> selected = new ArrayList<ProxyNode>();
        Map<String, ProxyNode> selectedByKey = new LinkedHashMap<String, ProxyNode>();
        for (ProxyNode node : parsed.getNodes()) {
            String key = node.getSourceKey();
            if (key != null && requestedKeys.contains(key) && !selectedByKey.containsKey(key)) {
                selectedByKey.put(key, node);
                selected.add(node);
            }
        }
        if (selected.isEmpty()) {
            throw new IllegalArgumentException("所选节点在订阅内容中不存在");
        }

        long now = System.currentTimeMillis();
        String targetSubId;
        List<Subscription> subscriptions = new ArrayList<Subscription>(snapshot.getSubscriptions());
        if (existing != null) {
            targetSubId = existing.getId();
            Subscription updatedSubscription = existing.toBuilder().updatedAt(now).lastError(null).build();
            int subscriptionIndex = indexOfSubscription(subscriptions, targetSubId);
            if (subscriptionIndex >= 0) {
                subscriptions.set(subscriptionIndex, updatedSubscription);
            } else {
                subscriptions.add(updatedSubscription);
            }
        } else {
            targetSubId = UUID.randomUUID().toString();
            subscriptions.add(new Subscription(targetSubId,
                    resolveSubscriptionName(name, normalizedUrl), normalizedUrl, now, null));
        }

        String activeNodeId = snapshot.getActiveNodeId();
        ProxyNode oldActiveTarget = findActiveTarget(snapshot, targetSubId, activeNodeId);

        Map<String, ProxyNode> oldTargetByKey = new LinkedHashMap<String, ProxyNode>();
        for (ProxyNode node : snapshot.getNodes()) {
            if (targetSubId.equals(node.getSubscriptionId()) && node.getSourceKey() != null
                    && !oldTargetByKey.containsKey(node.getSourceKey())) {
                oldTargetByKey.put(node.getSourceKey(), node);
            }
        }
        // 当前激活节点若在选中集合中，优先复用其 id，保证 activeNodeId 仍然有效
        if (oldActiveTarget != null && oldActiveTarget.getSourceKey() != null
                && selectedByKey.containsKey(oldActiveTarget.getSourceKey())) {
            oldTargetByKey.put(oldActiveTarget.getSourceKey(), oldActiveTarget);
        }

        List<ProxyNode> finalNodes = new ArrayList<ProxyNode>();
        Set<String> reservedNames = new HashSet<String>();
        Map<String, Integer> targetIndexByKey = new LinkedHashMap<String, Integer>();

        if (!replaceExisting) {
            // 合并模式：保留所有已有节点位置；选中且匹配到 sourceKey 的节点原地更新，其余新增追加
            for (ProxyNode node : snapshot.getNodes()) {
                ProxyNode selectedNode = null;
                if (targetSubId.equals(node.getSubscriptionId()) && node.getSourceKey() != null
                        && oldTargetByKey.get(node.getSourceKey()) == node) {
                    selectedNode = selectedByKey.get(node.getSourceKey());
                }
                if (selectedNode != null) {
                    ProxyNode updated = toImportedNode(selectedNode, node.getId(), targetSubId);
                    finalNodes.add(updated);
                    targetIndexByKey.put(selectedNode.getSourceKey(), finalNodes.size() - 1);
                } else {
                    finalNodes.add(node);
                    reservedNames.add(node.getName());
                }
            }
            for (ProxyNode selectedNode : selected) {
                String key = selectedNode.getSourceKey();
                if (!targetIndexByKey.containsKey(key)) {
                    ProxyNode added = toImportedNode(selectedNode, UUID.randomUUID().toString(), targetSubId);
                    finalNodes.add(added);
                    targetIndexByKey.put(key, finalNodes.size() - 1);
                }
            }
        } else {
            // 覆盖模式：移除该订阅全部旧节点，按解析顺序加入选中节点（同 sourceKey 复用旧 id）
            for (ProxyNode node : snapshot.getNodes()) {
                if (!targetSubId.equals(node.getSubscriptionId())) {
                    finalNodes.add(node);
                    reservedNames.add(node.getName());
                }
            }
            for (ProxyNode selectedNode : selected) {
                ProxyNode old = oldTargetByKey.get(selectedNode.getSourceKey());
                String nodeId = old == null ? UUID.randomUUID().toString() : old.getId();
                ProxyNode imported = toImportedNode(selectedNode, nodeId, targetSubId);
                finalNodes.add(imported);
                targetIndexByKey.put(selectedNode.getSourceKey(), finalNodes.size() - 1);
            }
        }

        assignUniqueNames(finalNodes, selected, targetIndexByKey, reservedNames);

        if (oldActiveTarget != null) {
            Integer activeIndex = oldActiveTarget.getSourceKey() == null
                    ? null : targetIndexByKey.get(oldActiveTarget.getSourceKey());
            if (activeIndex != null) {
                nodeService.applyActiveIfChanged(oldActiveTarget, finalNodes.get(activeIndex));
            } else if (replaceExisting) {
                // 覆盖模式删除了当前激活节点：先切回原生出站，成功后再保存
                nodeService.activateNativeOutbound();
                activeNodeId = NativeNode.NATIVE_ID;
            }
        }

        store.save(new NodeCatalog(finalNodes, subscriptions, activeNodeId));
        return new ImportResult(selected.size(), targetSubId);
    }

    /**
     * 立即刷新订阅：按 sourceKey 全量对账（更新字段保留 id 与 active、新增新 id、移除已不存在节点）。
     * 当前激活节点被移除时切回 native；当前激活节点连接字段变化时先事务式激活再保存，
     * 激活失败抛出 IOException 且不修改 store。
     */
    public RefreshResult refreshSubscription(String subscriptionId) throws IOException {
        String normalizedId = trimToNull(subscriptionId);
        if (normalizedId == null) {
            throw new IllegalArgumentException("订阅 id 不能为空");
        }
        NodeCatalog snapshot = store.snapshot();
        Subscription subscription = findSubscription(snapshot, normalizedId);
        if (subscription == null) {
            throw new IllegalArgumentException("订阅不存在: " + normalizedId);
        }
        String url = requireUrl(subscription.getUrl());
        ParsedSubscription parsed = fetchAndParse(url);

        Map<String, ProxyNode> oldByKey = new LinkedHashMap<String, ProxyNode>();
        for (ProxyNode node : snapshot.getNodes()) {
            if (normalizedId.equals(node.getSubscriptionId()) && node.getSourceKey() != null
                    && !oldByKey.containsKey(node.getSourceKey())) {
                oldByKey.put(node.getSourceKey(), node);
            }
        }
        String activeNodeId = snapshot.getActiveNodeId();
        ProxyNode oldActiveTarget = findActiveTarget(snapshot, normalizedId, activeNodeId);
        if (oldActiveTarget != null && oldActiveTarget.getSourceKey() != null) {
            oldByKey.put(oldActiveTarget.getSourceKey(), oldActiveTarget);
        }

        List<ProxyNode> finalNodes = new ArrayList<ProxyNode>();
        Set<String> reservedNames = new HashSet<String>();
        for (ProxyNode node : snapshot.getNodes()) {
            if (!normalizedId.equals(node.getSubscriptionId())) {
                finalNodes.add(node);
                reservedNames.add(node.getName());
            }
        }

        int added = 0;
        int updated = 0;
        Map<String, Integer> finalIndexByKey = new LinkedHashMap<String, Integer>();
        Set<String> matchedOldIds = new HashSet<String>();
        for (ProxyNode parsedNode : parsed.getNodes()) {
            String key = parsedNode.getSourceKey();
            if (key == null || finalIndexByKey.containsKey(key)) {
                continue;
            }
            ProxyNode old = oldByKey.get(key);
            ProxyNode effective;
            if (old != null) {
                effective = toImportedNode(parsedNode, old.getId(), normalizedId);
                matchedOldIds.add(old.getId());
                updated++;
            } else {
                effective = toImportedNode(parsedNode, UUID.randomUUID().toString(), normalizedId);
                added++;
            }
            finalNodes.add(effective);
            finalIndexByKey.put(key, finalNodes.size() - 1);
        }
        int removed = 0;
        for (ProxyNode node : snapshot.getNodes()) {
            if (normalizedId.equals(node.getSubscriptionId()) && !matchedOldIds.contains(node.getId())) {
                removed++;
            }
        }

        assignUniqueNames(finalNodes, parsed.getNodes(), finalIndexByKey, reservedNames);

        boolean activeFallback = false;
        if (oldActiveTarget != null) {
            Integer activeIndex = oldActiveTarget.getSourceKey() == null
                    ? null : finalIndexByKey.get(oldActiveTarget.getSourceKey());
            if (activeIndex != null) {
                nodeService.applyActiveIfChanged(oldActiveTarget, finalNodes.get(activeIndex));
            } else {
                nodeService.activateNativeOutbound();
                activeNodeId = NativeNode.NATIVE_ID;
                activeFallback = true;
            }
        }

        long now = System.currentTimeMillis();
        List<Subscription> subscriptions = new ArrayList<Subscription>(snapshot.getSubscriptions());
        int subscriptionIndex = indexOfSubscription(subscriptions, normalizedId);
        if (subscriptionIndex >= 0) {
            subscriptions.set(subscriptionIndex, subscription.toBuilder()
                    .updatedAt(now).lastError(null).build());
        }
        store.save(new NodeCatalog(finalNodes, subscriptions, activeNodeId));
        return new RefreshResult(added, updated, removed, activeFallback);
    }

    /**
     * 删除订阅及其节点；若当前激活节点属于该订阅，先切回原生出站，切换失败则不删除。
     */
    public void deleteSubscription(String subscriptionId) throws IOException {
        String normalizedId = trimToNull(subscriptionId);
        if (normalizedId == null) {
            throw new IllegalArgumentException("订阅 id 不能为空");
        }
        NodeCatalog snapshot = store.snapshot();
        Subscription subscription = findSubscription(snapshot, normalizedId);
        if (subscription == null) {
            throw new IllegalArgumentException("订阅不存在: " + normalizedId);
        }
        boolean activeInSubscription = false;
        for (ProxyNode node : snapshot.getNodes()) {
            if (normalizedId.equals(node.getSubscriptionId())
                    && node.getId() != null && node.getId().equals(snapshot.getActiveNodeId())) {
                activeInSubscription = true;
                break;
            }
        }
        if (activeInSubscription) {
            nodeService.switchActive(NativeNode.NATIVE_ID);
            snapshot = store.snapshot();
        }

        List<ProxyNode> finalNodes = new ArrayList<ProxyNode>();
        for (ProxyNode node : snapshot.getNodes()) {
            if (!normalizedId.equals(node.getSubscriptionId())) {
                finalNodes.add(node);
            }
        }
        List<Subscription> finalSubscriptions = new ArrayList<Subscription>();
        for (Subscription item : snapshot.getSubscriptions()) {
            if (!normalizedId.equals(item.getId())) {
                finalSubscriptions.add(item);
            }
        }
        String finalActiveNodeId = activeInSubscription
                ? NativeNode.NATIVE_ID : snapshot.getActiveNodeId();
        store.save(new NodeCatalog(finalNodes, finalSubscriptions, finalActiveNodeId));
    }

    private ParsedSubscription fetchAndParse(String url) throws IOException {
        String content = fetcher.fetch(url);
        ParsedSubscription parsed = parser.parse(content);
        return validateParsedSubscription(parsed);
    }

    /**
     * 解析后统一校验节点字段：校验失败的节点移出可导入节点并转入 unsupported，
     * 避免预览展示可导入但导入后无法激活；原因只保留中文字段错误说明，不含凭据。
     */
    private static ParsedSubscription validateParsedSubscription(ParsedSubscription parsed) {
        List<ProxyNode> validNodes = new ArrayList<ProxyNode>();
        List<ParsedSubscription.UnsupportedLine> unsupported =
                new ArrayList<ParsedSubscription.UnsupportedLine>(parsed.getUnsupported());
        boolean moved = false;
        for (ProxyNode node : parsed.getNodes()) {
            try {
                ProtocolValidator.validate(node);
                validNodes.add(node);
            } catch (IllegalArgumentException e) {
                moved = true;
                ProtocolType protocol = node.getProtocol();
                String scheme = protocol == null ? "" : protocol.wireName();
                //解析后已丢失原始行号，使用 0 表示行号不可得
                unsupported.add(new ParsedSubscription.UnsupportedLine(
                        0, scheme, buildValidationReason(e)));
            }
        }
        if (!moved) {
            return parsed;
        }
        return new ParsedSubscription(Collections.unmodifiableList(validNodes),
                Collections.unmodifiableList(unsupported), parsed.getTotalLines());
    }

    private static String buildValidationReason(IllegalArgumentException e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return "不可解析（节点字段无效）";
        }
        String sanitized = message.replace('\r', ' ').replace('\n', ' ').trim();
        if (sanitized.length() > 200) {
            sanitized = sanitized.substring(0, 200) + "...";
        }
        return "不可解析（" + sanitized + "）";
    }

    private static void assignUniqueNames(List<ProxyNode> finalNodes, List<ProxyNode> orderedParsedNodes,
                                          Map<String, Integer> indexByKey, Set<String> usedNames) {
        for (ProxyNode parsedNode : orderedParsedNodes) {
            Integer index = indexByKey.get(parsedNode.getSourceKey());
            if (index == null) {
                continue;
            }
            ProxyNode node = finalNodes.get(index);
            String uniqueName = uniqueName(node.getName(), usedNames);
            if (!uniqueName.equals(node.getName())) {
                finalNodes.set(index, node.toBuilder().name(uniqueName).build());
            }
        }
    }

    /**
     * 生成全局唯一显示名称：冲突时追加 " #2"、" #3"；已有编号后缀则从其下一个编号继续递增。
     */
    private static String uniqueName(String desired, Set<String> usedNames) {
        String base = trimToNull(desired);
        if (base == null) {
            base = "节点";
        }
        if (usedNames.add(base)) {
            return base;
        }
        int start = 2;
        Matcher matcher = NAME_SUFFIX_PATTERN.matcher(base);
        if (matcher.matches()) {
            String prefix = trimToNull(matcher.group(1));
            if (prefix != null) {
                try {
                    int suffix = Integer.parseInt(matcher.group(2));
                    base = prefix;
                    start = Math.max(2, suffix + 1);
                } catch (NumberFormatException ignored) {
                    //编号超出整数范围时按普通名称追加后缀
                }
            }
        }
        for (int n = start; n < Integer.MAX_VALUE; n++) {
            String candidate = base + " #" + n;
            if (usedNames.add(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("无法为节点生成唯一名称");
    }

    private static ProxyNode toImportedNode(ProxyNode parsedNode, String id, String subscriptionId) {
        return parsedNode.toBuilder()
                .id(id)
                .source(NodeSource.SUBSCRIPTION)
                .subscriptionId(subscriptionId)
                .sourceKey(parsedNode.getSourceKey())
                .build();
    }

    private static List<PreviewGroup> buildGroups(List<ProxyNode> nodes) {
        Map<ProtocolType, Map<String, Integer>> grouped = new LinkedHashMap<ProtocolType, Map<String, Integer>>();
        for (ProxyNode node : nodes) {
            ProtocolType protocol = node.getProtocol();
            if (protocol == null) {
                continue;
            }
            Map<String, Integer> details = grouped.get(protocol);
            if (details == null) {
                details = new LinkedHashMap<String, Integer>();
                grouped.put(protocol, details);
            }
            String detail = groupDetail(node);
            Integer count = details.get(detail);
            details.put(detail, count == null ? 1 : count + 1);
        }
        List<PreviewGroup> groups = new ArrayList<PreviewGroup>();
        for (Map.Entry<ProtocolType, Map<String, Integer>> protocolEntry : grouped.entrySet()) {
            for (Map.Entry<String, Integer> detailEntry : protocolEntry.getValue().entrySet()) {
                groups.add(new PreviewGroup(protocolEntry.getKey(), detailEntry.getValue(), detailEntry.getKey()));
            }
        }
        return groups;
    }

    private static String groupDetail(ProxyNode node) {
        if (node.getProtocol() == null) {
            return "";
        }
        switch (node.getProtocol()) {
            case VLESS:
                String security = normalizeLower(node.getSecurity());
                String transport = "ws".equals(normalizeLower(node.getTransport())) ? "WS" : "TCP";
                if ("reality".equals(security)) {
                    return "Reality/" + transport;
                }
                if ("tls".equals(security)) {
                    return "TLS/" + transport;
                }
                return transport;
            case HYSTERIA2:
                return "QUIC";
            case TROJAN:
                return "TLS";
            default:
                return node.getProtocol().wireName();
        }
    }

    private static String summaryOf(ProxyNode node) {
        if (node.getProtocol() == null) {
            return "";
        }
        switch (node.getProtocol()) {
            case VLESS:
                return vlessSummary(node);
            case HYSTERIA2:
                return hysteria2Summary(node);
            case TROJAN:
                return "TLS";
            default:
                return node.getProtocol().wireName();
        }
    }

    private static String vlessSummary(ProxyNode node) {
        List<String> parts = new ArrayList<String>();
        String security = normalizeLower(node.getSecurity());
        if ("reality".equals(security)) {
            parts.add("Reality");
        } else if ("tls".equals(security)) {
            parts.add("TLS");
        }
        if (!isBlank(node.getFlow())) {
            parts.add("Vision");
        }
        if ("ws".equals(normalizeLower(node.getTransport()))) {
            parts.add("WS");
        }
        if (parts.isEmpty()) {
            parts.add("TCP");
        }
        return String.join(" · ", parts);
    }

    private static String hysteria2Summary(ProxyNode node) {
        List<String> parts = new ArrayList<String>();
        parts.add("QUIC");
        if (!isBlank(node.getPortHopping())) {
            parts.add("端口跳跃");
        }
        if (!isBlank(node.getObfsType())) {
            parts.add("obfs");
        }
        return String.join(" · ", parts);
    }

    private static String resolveSubscriptionName(String name, String url) {
        String trimmed = trimToNull(name);
        if (trimmed != null) {
            return trimmed;
        }
        try {
            URI uri = new URI(url);
            String host = trimToNull(uri.getHost());
            if (host != null) {
                return host;
            }
        } catch (URISyntaxException ignored) {
            //链接格式特殊时回落默认名称，避免把含 token 的原始链接带入名称
        }
        return "订阅";
    }

    private static Subscription findSubscriptionByUrl(NodeCatalog snapshot, String url) {
        for (Subscription subscription : snapshot.getSubscriptions()) {
            String storedUrl = trimToNull(subscription.getUrl());
            if (storedUrl != null && storedUrl.equals(url)) {
                return subscription;
            }
        }
        return null;
    }

    private static Subscription findSubscription(NodeCatalog snapshot, String id) {
        for (Subscription subscription : snapshot.getSubscriptions()) {
            if (id.equals(subscription.getId())) {
                return subscription;
            }
        }
        return null;
    }

    private static int indexOfSubscription(List<Subscription> subscriptions, String id) {
        for (int i = 0; i < subscriptions.size(); i++) {
            if (id.equals(subscriptions.get(i).getId())) {
                return i;
            }
        }
        return -1;
    }

    private static ProxyNode findActiveTarget(NodeCatalog snapshot, String subscriptionId, String activeNodeId) {
        if (activeNodeId == null || NativeNode.NATIVE_ID.equals(activeNodeId)) {
            return null;
        }
        for (ProxyNode node : snapshot.getNodes()) {
            if (activeNodeId.equals(node.getId()) && subscriptionId.equals(node.getSubscriptionId())) {
                return node;
            }
        }
        return null;
    }

    private static String requireUrl(String url) {
        String trimmed = trimToNull(url);
        if (trimmed == null) {
            throw new IllegalArgumentException("订阅链接不能为空");
        }
        return trimmed;
    }

    private static String normalizeLower(String value) {
        String trimmed = trimToNull(value);
        return trimmed == null ? null : trimmed.toLowerCase(Locale.ROOT);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isBlank(String value) {
        return trimToNull(value) == null;
    }

    /**
     * 导入结果。
     */
    @Getter
    @AllArgsConstructor
    public static final class ImportResult {

        /**
         * 本次选中并导入的节点数量
         */
        private final int importedCount;

        /**
         * 节点归属的订阅 id（新建或复用已有订阅）
         */
        private final String subscriptionId;
    }

    /**
     * 刷新结果。
     */
    @Getter
    @AllArgsConstructor
    public static final class RefreshResult {

        /**
         * 新增节点数量
         */
        private final int added;

        /**
         * 按 sourceKey 匹配并更新的节点数量
         */
        private final int updated;

        /**
         * 被移除的旧节点数量
         */
        private final int removed;

        /**
         * 当前激活节点被移除并回退原生的标记
         */
        private final boolean activeFallback;
    }
}
