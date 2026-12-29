package com.kdyzm.trojan.client.netty.web;

import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.proxy.NativeNode;
import com.kdyzm.trojan.client.netty.proxy.NodeCatalog;
import com.kdyzm.trojan.client.netty.proxy.NodeCatalogView;
import com.kdyzm.trojan.client.netty.proxy.NodeSource;
import com.kdyzm.trojan.client.netty.proxy.ProtocolType;
import com.kdyzm.trojan.client.netty.proxy.ProxyNode;
import com.kdyzm.trojan.client.netty.proxy.Subscription;
import com.kdyzm.trojan.client.netty.proxy.ParsedSubscription;
import com.kdyzm.trojan.client.netty.proxy.SubscriptionPreview;
import com.kdyzm.trojan.client.netty.proxy.SubscriptionService;
import com.kdyzm.trojan.client.netty.singbox.CoreStatus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 节点管理 API 的 JSON 序列化：catalog（节点/订阅/内核状态）、订阅预览、写操作结果与错误对象。
 * 所有输出经 MiniJsonWriter 转义，不返回原生节点密码与完整订阅 URL。
 */
public final class NodeJsonWriter {

    private static final String MASK = "***";

    private NodeJsonWriter() {
    }

    /**
     * 节点目录：{"activeNodeId","nodes":[...],"subscriptions":[...],"core":{...}}。
     * 原生节点虚拟合成且不含 password 明文；普通节点 fields 含编辑所需协议字段（本机管理页使用）。
     */
    public static String catalog(NodeCatalogView view, ConfigProperties props) {
        NodeCatalog catalog = view.getCatalog();
        ProxyNode nativeNode = view.getNativeNode();
        if (nativeNode == null) {
            if (props == null) {
                nativeNode = ProxyNode.builder()
                        .id(NativeNode.NATIVE_ID).name("原生 Trojan")
                        .protocol(ProtocolType.TROJAN).source(NodeSource.NATIVE)
                        .allowInsecure(false).build();
            } else {
                nativeNode = NativeNode.fromConfig(props);
            }
        }
        NodeCatalog safeCatalog = catalog == null
                ? new NodeCatalog(Collections.<ProxyNode>emptyList(),
                Collections.<Subscription>emptyList(), NativeNode.NATIVE_ID)
                : catalog;
        String activeNodeId = safeCatalog.getActiveNodeId() == null
                ? NativeNode.NATIVE_ID : safeCatalog.getActiveNodeId();

        Map<String, String> subscriptionNames = new HashMap<String, String>();
        for (Subscription subscription : safeCatalog.getSubscriptions()) {
            if (subscription.getId() != null) {
                subscriptionNames.put(subscription.getId(), subscription.getName());
            }
        }

        List<String> nodeJsons = new ArrayList<String>();
        nodeJsons.add(nativeNodeJson(nativeNode));
        for (ProxyNode node : safeCatalog.getNodes()) {
            nodeJsons.add(nodeJson(node, subscriptionNames));
        }

        List<String> subscriptionJsons = new ArrayList<String>();
        for (Subscription subscription : safeCatalog.getSubscriptions()) {
            int nodeCount = countNodes(safeCatalog.getNodes(), subscription.getId());
            subscriptionJsons.add(subscriptionJson(subscription, nodeCount));
        }

        return MiniJsonWriter.object(
                MiniJsonWriter.field("activeNodeId", activeNodeId),
                MiniJsonWriter.fieldRaw("nodes", array(nodeJsons)),
                MiniJsonWriter.fieldRaw("subscriptions", array(subscriptionJsons)),
                MiniJsonWriter.fieldRaw("core", coreJson(view.getCore())));
    }

    /**
     * 内核状态对象：state, platform, binaryPath, version, error, localPort。
     */
    public static String coreJson(CoreStatus core) {
        CoreStatus status = core == null
                ? new CoreStatus(CoreStatus.State.NOT_REQUIRED, null, null, null, null, null) : core;
        String state = status.getState() == null ? CoreStatus.State.NOT_REQUIRED.name()
                : status.getState().name();
        return MiniJsonWriter.object(
                MiniJsonWriter.field("state", state),
                MiniJsonWriter.fieldRaw("platform", MiniJsonWriter.nullable(status.getPlatformId())),
                MiniJsonWriter.fieldRaw("binaryPath", MiniJsonWriter.nullable(status.getBinaryPath())),
                MiniJsonWriter.fieldRaw("version", MiniJsonWriter.nullable(status.getVersion())),
                MiniJsonWriter.fieldRaw("error", MiniJsonWriter.nullable(status.getError())),
                MiniJsonWriter.fieldRaw("localPort", status.getLocalPort() == null
                        ? "null" : String.valueOf(status.getLocalPort())));
    }

    /**
     * 订阅预览对象：total, supported, groups, nodes, unsupported。
     */
    public static String preview(SubscriptionPreview preview) {
        if (preview == null) {
            return MiniJsonWriter.object(
                    MiniJsonWriter.field("total", 0),
                    MiniJsonWriter.field("supported", 0),
                    MiniJsonWriter.fieldRaw("groups", "[]"),
                    MiniJsonWriter.fieldRaw("nodes", "[]"),
                    MiniJsonWriter.fieldRaw("unsupported", "[]"));
        }
        List<String> groups = new ArrayList<String>();
        for (SubscriptionPreview.PreviewGroup group : preview.getGroups()) {
            groups.add(MiniJsonWriter.object(
                    MiniJsonWriter.field("protocol", protocolName(group.getProtocol())),
                    MiniJsonWriter.field("count", group.getCount()),
                    MiniJsonWriter.field("detail", group.getDetail() == null ? "" : group.getDetail())));
        }
        List<String> nodes = new ArrayList<String>();
        for (SubscriptionPreview.PreviewNode node : preview.getNodes()) {
            nodes.add(MiniJsonWriter.object(
                    MiniJsonWriter.field("key", node.getKey()),
                    MiniJsonWriter.field("name", node.getName()),
                    MiniJsonWriter.field("protocol", protocolName(node.getProtocol())),
                    MiniJsonWriter.field("server", node.getServer() == null ? "" : node.getServer()),
                    MiniJsonWriter.field("port", node.getPort()),
                    MiniJsonWriter.field("summary", node.getSummary() == null ? "" : node.getSummary())));
        }
        List<String> unsupported = new ArrayList<String>();
        for (ParsedSubscription.UnsupportedLine line : preview.getUnsupported()) {
            unsupported.add(MiniJsonWriter.object(
                    MiniJsonWriter.field("lineNumber", line.getLineNumber()),
                    MiniJsonWriter.field("scheme", line.getScheme() == null ? "" : line.getScheme()),
                    MiniJsonWriter.field("reason", line.getReason() == null ? "" : line.getReason())));
        }
        return MiniJsonWriter.object(
                MiniJsonWriter.field("total", preview.getTotal()),
                MiniJsonWriter.field("supported", preview.getSupported()),
                MiniJsonWriter.fieldRaw("groups", array(groups)),
                MiniJsonWriter.fieldRaw("nodes", array(nodes)),
                MiniJsonWriter.fieldRaw("unsupported", array(unsupported)));
    }

    public static String importResult(SubscriptionService.ImportResult result) {
        return MiniJsonWriter.object(
                MiniJsonWriter.field("importedCount", result.getImportedCount()),
                MiniJsonWriter.field("subscriptionId", result.getSubscriptionId()));
    }

    public static String refreshResult(SubscriptionService.RefreshResult result) {
        return MiniJsonWriter.object(
                MiniJsonWriter.field("added", result.getAdded()),
                MiniJsonWriter.field("updated", result.getUpdated()),
                MiniJsonWriter.field("removed", result.getRemoved()),
                MiniJsonWriter.field("activeFallback", result.isActiveFallback()));
    }

    public static String ok() {
        return MiniJsonWriter.object(MiniJsonWriter.field("ok", true));
    }

    public static String error(String message) {
        return MiniJsonWriter.object(MiniJsonWriter.field("error",
                message == null || message.trim().isEmpty() ? "未知错误" : message));
    }

    /**
     * 脱敏订阅 URL：仅保留协议 + 域名，以及路径/查询串前 6 后 4 字符；路径/查询串不足 10 字符时
     * 保留协议 + 域名并追加 ***；无法解析时返回 ***。
     */
    public static String maskUrl(String url) {
        if (url == null) {
            return MASK;
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            return MASK;
        }
        int schemeEnd = trimmed.indexOf("://");
        if (schemeEnd <= 0) {
            return maskOpaque(trimmed);
        }
        String prefix = trimmed.substring(0, schemeEnd + 3);
        String rest = trimmed.substring(schemeEnd + 3);
        int authorityEnd = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                authorityEnd = i;
                break;
            }
        }
        String authority = rest.substring(0, authorityEnd);
        // 去掉可能携带 token 的 userinfo，仅保留主机（含端口）
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
            authority = authority.substring(at + 1);
        }
        if (authority.isEmpty()) {
            return MASK;
        }
        String suffix = rest.substring(authorityEnd);
        if (suffix.length() <= 10) {
            return prefix + authority + MASK;
        }
        return prefix + authority + suffix.substring(0, 6) + MASK
                + suffix.substring(suffix.length() - 4);
    }

    private static String maskOpaque(String value) {
        if (value.length() <= 10) {
            return MASK;
        }
        return value.substring(0, 6) + MASK + value.substring(value.length() - 4);
    }

    private static String nativeNodeJson(ProxyNode nativeNode) {
        return MiniJsonWriter.object(
                MiniJsonWriter.field("id", NativeNode.NATIVE_ID),
                MiniJsonWriter.field("name", nativeNode.getName() == null ? "原生 Trojan" : nativeNode.getName()),
                MiniJsonWriter.field("protocol", protocolName(nativeNode.getProtocol())),
                MiniJsonWriter.field("native", true),
                MiniJsonWriter.field("source", NodeSource.NATIVE.name()),
                MiniJsonWriter.fieldRaw("server", MiniJsonWriter.nullable(nativeNode.getServer())),
                MiniJsonWriter.field("port", nativeNode.getPort()),
                MiniJsonWriter.field("passwordConfigured", !isBlank(nativeNode.getPassword())),
                MiniJsonWriter.field("summary", summaryOf(nativeNode)));
    }

    private static String nodeJson(ProxyNode node, Map<String, String> subscriptionNames) {
        NodeSource source = node.getSource() == null ? NodeSource.MANUAL : node.getSource();
        String subscriptionId = node.getSubscriptionId();
        String subscriptionName = subscriptionId == null ? null : subscriptionNames.get(subscriptionId);
        return MiniJsonWriter.object(
                MiniJsonWriter.field("id", node.getId() == null ? "" : node.getId()),
                MiniJsonWriter.field("name", node.getName() == null ? "" : node.getName()),
                MiniJsonWriter.field("protocol", protocolName(node.getProtocol())),
                MiniJsonWriter.field("native", false),
                MiniJsonWriter.field("source", source.name()),
                MiniJsonWriter.fieldRaw("subscriptionId", MiniJsonWriter.nullable(subscriptionId)),
                MiniJsonWriter.fieldRaw("subscriptionName", MiniJsonWriter.nullable(subscriptionName)),
                MiniJsonWriter.fieldRaw("server", MiniJsonWriter.nullable(node.getServer())),
                MiniJsonWriter.field("port", node.getPort()),
                MiniJsonWriter.field("summary", summaryOf(node)),
                MiniJsonWriter.fieldRaw("fields", fieldsJson(node)));
    }

    /**
     * 节点协议字段对象：返回编辑表单所需字段（非 native 节点包含 password/uuid 明文供本机编辑）。
     */
    private static String fieldsJson(ProxyNode node) {
        ProtocolType protocol = node.getProtocol();
        List<String> fields = new ArrayList<String>();
        if (protocol == null) {
            return MiniJsonWriter.object();
        }
        switch (protocol) {
            case VLESS:
                fields.add(nullableField("uuid", node.getUuid()));
                fields.add(nullableField("flow", node.getFlow()));
                fields.add(nullableField("transport", node.getTransport()));
                fields.add(nullableField("security", node.getSecurity()));
                fields.add(nullableField("sni", node.getSni()));
                fields.add(nullableField("fingerprint", node.getFingerprint()));
                fields.add(nullableField("publicKey", node.getPublicKey()));
                fields.add(nullableField("shortId", node.getShortId()));
                fields.add(MiniJsonWriter.field("allowInsecure", node.isAllowInsecure()));
                fields.add(nullableField("wsPath", node.getWsPath()));
                fields.add(nullableField("wsHost", node.getWsHost()));
                fields.add(nullableField("alpn", node.getAlpn()));
                break;
            case HYSTERIA2:
                fields.add(nullableField("password", node.getPassword()));
                fields.add(nullableField("sni", node.getSni()));
                fields.add(MiniJsonWriter.field("allowInsecure", node.isAllowInsecure()));
                fields.add(nullableField("obfsType", node.getObfsType()));
                fields.add(nullableField("obfsPassword", node.getObfsPassword()));
                fields.add(nullableIntegerField("upMbps", node.getUpMbps()));
                fields.add(nullableIntegerField("downMbps", node.getDownMbps()));
                fields.add(nullableField("portHopping", node.getPortHopping()));
                fields.add(nullableField("pinSha256", node.getPinSha256()));
                fields.add(nullableField("alpn", node.getAlpn()));
                break;
            case TROJAN:
                fields.add(nullableField("password", node.getPassword()));
                fields.add(nullableField("sni", node.getSni()));
                fields.add(MiniJsonWriter.field("allowInsecure", node.isAllowInsecure()));
                fields.add(nullableField("alpn", node.getAlpn()));
                break;
            default:
                break;
        }
        return MiniJsonWriter.object(fields.toArray(new String[0]));
    }

    private static String subscriptionJson(Subscription subscription, int nodeCount) {
        return MiniJsonWriter.object(
                MiniJsonWriter.field("id", subscription.getId() == null ? "" : subscription.getId()),
                MiniJsonWriter.field("name", subscription.getName() == null ? "" : subscription.getName()),
                MiniJsonWriter.field("maskedUrl", maskUrl(subscription.getUrl())),
                MiniJsonWriter.field("nodeCount", nodeCount),
                MiniJsonWriter.field("updatedAt", subscription.getUpdatedAt()),
                MiniJsonWriter.fieldRaw("lastError", MiniJsonWriter.nullable(subscription.getLastError())));
    }

    private static int countNodes(List<ProxyNode> nodes, String subscriptionId) {
        if (subscriptionId == null) {
            return 0;
        }
        int count = 0;
        for (ProxyNode node : nodes) {
            if (subscriptionId.equals(node.getSubscriptionId())) {
                count++;
            }
        }
        return count;
    }

    /**
     * 传输/安全摘要：Trojan 为 TLS；VLESS 由 security/flow/transport 组合；Hysteria2 由 QUIC 与端口跳跃/obfs 组合。
     */
    static String summaryOf(ProxyNode node) {
        if (node == null || node.getProtocol() == null) {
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

    private static String protocolName(ProtocolType protocol) {
        return protocol == null ? "" : protocol.name();
    }

    private static String nullableField(String name, String value) {
        return MiniJsonWriter.fieldRaw(name, MiniJsonWriter.nullable(value));
    }

    private static String nullableIntegerField(String name, Integer value) {
        return MiniJsonWriter.fieldRaw(name, value == null ? "null" : String.valueOf(value));
    }

    private static String array(List<String> items) {
        return "[" + String.join(",", items) + "]";
    }

    private static String normalizeLower(String value) {
        String trimmed = value == null ? null : value.trim();
        return trimmed == null || trimmed.isEmpty() ? null : trimmed.toLowerCase(Locale.ROOT);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
