package com.kdyzm.trojan.client.netty.proxy;

import lombok.extern.slf4j.Slf4j;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 节点目录持久化：data/nodes.yml（SnakeYAML 读写、同目录临时文件 + 原子移动）。
 * 文件不存在时为空目录并激活原生节点；损坏文件加载时记录告警并回退为空目录 + 原生节点，
 * 不覆盖原文件直到调用方显式 save；内存快照使用不可变列表。
 */
@Slf4j
public final class NodeStore {

    private static final int VERSION = 1;

    private final Path file;
    private volatile NodeCatalog catalog = emptyCatalog();

    public NodeStore(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("节点文件路径不能为空");
        }
        this.file = file;
    }

    /**
     * 从磁盘加载节点目录。任何解析异常都不向外抛出，回退为空目录并激活原生节点。
     */
    public synchronized void load() {
        if (!Files.isRegularFile(file)) {
            catalog = emptyCatalog();
            return;
        }
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            //使用 SafeConstructor 读取，避免加载任意 Java 类型标签
            Object loaded = new Yaml(new SafeConstructor()).load(reader);
            if (loaded == null) {
                catalog = emptyCatalog();
                return;
            }
            if (!(loaded instanceof Map)) {
                log.warn("读取 nodes.yml 失败：顶层结构不是映射，已回退为空节点目录并激活原生节点");
                catalog = emptyCatalog();
                return;
            }
            ParsedCatalog parsed = parseCatalog((Map<?, ?>) loaded);
            catalog = immutableCatalog(parsed.nodes, parsed.subscriptions, parsed.activeNodeId);
        } catch (Exception e) {
            log.warn("读取 nodes.yml 失败，已回退为空节点目录并激活原生节点（保留原文件直到显式保存）: {}",
                    describeException(e));
            catalog = emptyCatalog();
        }
    }

    /**
     * 返回当前内存快照，nodes/subscriptions 均为不可变列表。
     */
    public synchronized NodeCatalog snapshot() {
        return catalog;
    }

    /**
     * 原子写入节点目录：先写同目录临时文件再替换目标文件，失败保留旧文件并抛出 IOException。
     * 保存前会忽略原生节点，并把无效的 activeNodeId 规范为 native-trojan。
     */
    public synchronized void save(NodeCatalog input) throws IOException {
        if (input == null) {
            throw new IOException("节点目录不能为空");
        }
        List<ProxyNode> nodes = copyNodes(input.getNodes());
        List<Subscription> subscriptions = copySubscriptions(input.getSubscriptions());
        String activeNodeId = normalizeActiveNodeId(input.getActiveNodeId(), nodes);
        NodeCatalog normalized = immutableCatalog(nodes, subscriptions, activeNodeId);

        Path target = file.toAbsolutePath();
        Path dir = target.getParent();
        Path temp = null;
        try {
            if (dir != null) {
                Files.createDirectories(dir);
            }
            temp = Files.createTempFile(dir, "nodes-", ".tmp");
            Map<String, Object> root = toYamlMap(normalized);
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                new Yaml().dump(root, writer);
            }
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } catch (IOException e) {
            throw new IOException("写入 nodes.yml 失败: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new IOException("写入 nodes.yml 失败: " + e.getMessage(), e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    //清理临时文件失败不掩盖原始异常
                }
            }
        }
        catalog = normalized;
    }

    private static NodeCatalog emptyCatalog() {
        return immutableCatalog(Collections.<ProxyNode>emptyList(),
                Collections.<Subscription>emptyList(), NativeNode.NATIVE_ID);
    }

    private static NodeCatalog immutableCatalog(List<ProxyNode> nodes, List<Subscription> subscriptions,
                                                String activeNodeId) {
        List<ProxyNode> nodeView = Collections.unmodifiableList(new ArrayList<>(nodes));
        List<Subscription> subscriptionView = Collections.unmodifiableList(new ArrayList<>(subscriptions));
        return new NodeCatalog(nodeView, subscriptionView, activeNodeId);
    }

    private ParsedCatalog parseCatalog(Map<?, ?> root) {
        Object versionValue = root.get("version");
        if (versionValue != null) {
            try {
                Integer version = parseInteger(versionValue);
                if (version == null || version != VERSION) {
                    log.warn("nodes.yml 的 version 不受支持（期望 {}，实际 {}），仍尝试按当前结构读取",
                            VERSION, versionValue);
                }
            } catch (RuntimeException e) {
                log.warn("nodes.yml 的 version 字段无效，仍尝试按当前结构读取: {}", versionValue);
            }
        }

        List<ProxyNode> nodes = new ArrayList<>();
        Object rawNodes = root.get("nodes");
        if (rawNodes instanceof List) {
            int index = 0;
            for (Object item : (List<?>) rawNodes) {
                index++;
                ProxyNode node = parseNode(item, index);
                if (node == null) {
                    continue;
                }
                if (isNativeNode(node)) {
                    log.warn("nodes.yml 第 {} 个节点是原生节点，已忽略（原生节点仅来自 config.yml）", index);
                    continue;
                }
                nodes.add(node);
            }
        } else if (rawNodes != null) {
            log.warn("nodes.yml 的 nodes 字段不是列表，已忽略");
        }

        List<Subscription> subscriptions = new ArrayList<>();
        Object rawSubscriptions = root.get("subscriptions");
        if (rawSubscriptions instanceof List) {
            int index = 0;
            for (Object item : (List<?>) rawSubscriptions) {
                index++;
                Subscription subscription = parseSubscription(item, index);
                if (subscription != null) {
                    subscriptions.add(subscription);
                }
            }
        } else if (rawSubscriptions != null) {
            log.warn("nodes.yml 的 subscriptions 字段不是列表，已忽略");
        }

        String activeNodeId = trimToNull(stringValue(root.get("activeNodeId")));
        if (activeNodeId == null) {
            activeNodeId = NativeNode.NATIVE_ID;
        } else if (!NativeNode.NATIVE_ID.equals(activeNodeId) && !containsNode(nodes, activeNodeId)) {
            log.warn("nodes.yml 的 activeNodeId 指向不存在的节点 {}，已回退为 {}",
                    activeNodeId, NativeNode.NATIVE_ID);
            activeNodeId = NativeNode.NATIVE_ID;
        }
        return new ParsedCatalog(nodes, subscriptions, activeNodeId);
    }

    private ProxyNode parseNode(Object item, int index) {
        if (!(item instanceof Map)) {
            log.warn("nodes.yml 第 {} 个节点格式无效，已忽略", index);
            return null;
        }
        Map<?, ?> map = (Map<?, ?>) item;
        try {
            String id = trimToNull(stringValue(map.get("id")));
            if (id == null) {
                log.warn("nodes.yml 第 {} 个节点缺少 id，已忽略", index);
                return null;
            }
            ProtocolType protocol = ProtocolType.parse(stringValue(map.get("protocol")));
            String server = stringValue(map.get("server"));
            if (server == null || server.trim().isEmpty()) {
                log.warn("nodes.yml 第 {} 个节点缺少 server，已忽略", index);
                return null;
            }
            Integer port = parseInteger(map.get("port"));
            if (port == null || port < 1 || port > 65535) {
                log.warn("nodes.yml 第 {} 个节点端口无效，已忽略", index);
                return null;
            }
            NodeSource source = parseSource(map.get("source"));

            Map<?, ?> block = protocolBlock(map, protocol);
            ProxyNode.ProxyNodeBuilder builder = ProxyNode.builder()
                    .id(id)
                    .name(stringValue(map.get("name")))
                    .protocol(protocol)
                    .server(server)
                    .port(port)
                    .source(source)
                    .subscriptionId(stringValue(map.get("subscriptionId")))
                    .sourceKey(stringValue(map.get("sourceKey")))
                    .allowInsecure(parseBoolean(block.get("allowInsecure"), false))
                    .alpn(stringValue(block.get("alpn")));
            switch (protocol) {
                case VLESS:
                    builder.uuid(stringValue(block.get("uuid")))
                            .flow(stringValue(block.get("flow")))
                            .transport(stringValue(block.get("transport")))
                            .security(stringValue(block.get("security")))
                            .sni(stringValue(block.get("sni")))
                            .fingerprint(stringValue(block.get("fingerprint")))
                            .publicKey(stringValue(block.get("publicKey")))
                            .shortId(stringValue(block.get("shortId")))
                            .wsPath(stringValue(block.get("wsPath")))
                            .wsHost(stringValue(block.get("wsHost")));
                    break;
                case HYSTERIA2:
                    builder.password(stringValue(block.get("password")))
                            .sni(stringValue(block.get("sni")))
                            .obfsType(stringValue(block.get("obfsType")))
                            .obfsPassword(stringValue(block.get("obfsPassword")))
                            .upMbps(parseInteger(block.get("upMbps")))
                            .downMbps(parseInteger(block.get("downMbps")))
                            .portHopping(stringValue(block.get("portHopping")))
                            .pinSha256(stringValue(block.get("pinSha256")));
                    break;
                case TROJAN:
                    builder.password(stringValue(block.get("password")))
                            .sni(stringValue(block.get("sni")));
                    break;
                default:
                    throw new IllegalArgumentException("不支持的节点协议: " + protocol);
            }
            return builder.build();
        } catch (RuntimeException e) {
            log.warn("nodes.yml 第 {} 个节点解析失败，已忽略: {}", index, e.getMessage());
            return null;
        }
    }

    private Map<?, ?> protocolBlock(Map<?, ?> nodeMap, ProtocolType protocol) {
        Object value = nodeMap.get(protocol.wireName());
        if (value == null) {
            return Collections.emptyMap();
        }
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException("协议字段块 " + protocol.wireName() + " 格式无效");
        }
        return (Map<?, ?>) value;
    }

    private Subscription parseSubscription(Object item, int index) {
        if (!(item instanceof Map)) {
            log.warn("nodes.yml 第 {} 个订阅格式无效，已忽略", index);
            return null;
        }
        Map<?, ?> map = (Map<?, ?>) item;
        try {
            String id = trimToNull(stringValue(map.get("id")));
            if (id == null) {
                log.warn("nodes.yml 第 {} 个订阅缺少 id，已忽略", index);
                return null;
            }
            return new Subscription(
                    id,
                    stringValue(map.get("name")),
                    stringValue(map.get("url")),
                    parseLong(map.get("updatedAt"), 0L),
                    stringValue(map.get("lastError")));
        } catch (RuntimeException e) {
            log.warn("nodes.yml 第 {} 个订阅解析失败，已忽略: {}", index, e.getMessage());
            return null;
        }
    }

    private Map<String, Object> toYamlMap(NodeCatalog catalog) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", VERSION);
        root.put("activeNodeId", catalog.getActiveNodeId());
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (ProxyNode node : catalog.getNodes()) {
            nodes.add(nodeToMap(node));
        }
        root.put("nodes", nodes);
        List<Map<String, Object>> subscriptions = new ArrayList<>();
        for (Subscription subscription : catalog.getSubscriptions()) {
            subscriptions.add(subscriptionToMap(subscription));
        }
        root.put("subscriptions", subscriptions);
        return root;
    }

    private static Map<String, Object> nodeToMap(ProxyNode node) {
        if (node.getProtocol() == null) {
            throw new IllegalArgumentException("节点协议不能为空，id=" + node.getId());
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", node.getId());
        map.put("name", node.getName());
        map.put("protocol", node.getProtocol().name());
        map.put("server", node.getServer());
        map.put("port", node.getPort());
        map.put("source", node.getSource() == null ? NodeSource.MANUAL.name() : node.getSource().name());
        putIfNotNull(map, "subscriptionId", node.getSubscriptionId());
        putIfNotNull(map, "sourceKey", node.getSourceKey());

        Map<String, Object> block = new LinkedHashMap<>();
        switch (node.getProtocol()) {
            case VLESS:
                putIfNotNull(block, "uuid", node.getUuid());
                putIfNotNull(block, "flow", node.getFlow());
                putIfNotNull(block, "transport", node.getTransport());
                putIfNotNull(block, "security", node.getSecurity());
                putIfNotNull(block, "sni", node.getSni());
                putIfNotNull(block, "fingerprint", node.getFingerprint());
                putIfNotNull(block, "publicKey", node.getPublicKey());
                putIfNotNull(block, "shortId", node.getShortId());
                block.put("allowInsecure", node.isAllowInsecure());
                putIfNotNull(block, "wsPath", node.getWsPath());
                putIfNotNull(block, "wsHost", node.getWsHost());
                putIfNotNull(block, "alpn", node.getAlpn());
                break;
            case HYSTERIA2:
                putIfNotNull(block, "password", node.getPassword());
                putIfNotNull(block, "sni", node.getSni());
                block.put("allowInsecure", node.isAllowInsecure());
                putIfNotNull(block, "obfsType", node.getObfsType());
                putIfNotNull(block, "obfsPassword", node.getObfsPassword());
                putIfNotNull(block, "upMbps", node.getUpMbps());
                putIfNotNull(block, "downMbps", node.getDownMbps());
                putIfNotNull(block, "portHopping", node.getPortHopping());
                putIfNotNull(block, "pinSha256", node.getPinSha256());
                putIfNotNull(block, "alpn", node.getAlpn());
                break;
            case TROJAN:
                putIfNotNull(block, "password", node.getPassword());
                putIfNotNull(block, "sni", node.getSni());
                block.put("allowInsecure", node.isAllowInsecure());
                putIfNotNull(block, "alpn", node.getAlpn());
                break;
            default:
                throw new IllegalArgumentException("不支持的节点协议: " + node.getProtocol());
        }
        map.put(node.getProtocol().wireName(), block);
        return map;
    }

    private static Map<String, Object> subscriptionToMap(Subscription subscription) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", subscription.getId());
        map.put("name", subscription.getName());
        map.put("url", subscription.getUrl());
        map.put("updatedAt", subscription.getUpdatedAt());
        putIfNotNull(map, "lastError", subscription.getLastError());
        return map;
    }

    private static List<ProxyNode> copyNodes(List<ProxyNode> raw) {
        List<ProxyNode> result = new ArrayList<>();
        if (raw == null) {
            return result;
        }
        for (ProxyNode node : raw) {
            if (node == null) {
                continue;
            }
            if (isNativeNode(node)) {
                log.warn("原生节点不写入 nodes.yml，已忽略 id={}", node.getId());
                continue;
            }
            result.add(node);
        }
        return result;
    }

    private static List<Subscription> copySubscriptions(List<Subscription> raw) {
        List<Subscription> result = new ArrayList<>();
        if (raw == null) {
            return result;
        }
        for (Subscription subscription : raw) {
            if (subscription != null) {
                result.add(subscription);
            }
        }
        return result;
    }

    private static String normalizeActiveNodeId(String rawActiveNodeId, List<ProxyNode> nodes) {
        String candidate = trimToNull(rawActiveNodeId);
        if (candidate == null) {
            return NativeNode.NATIVE_ID;
        }
        if (NativeNode.NATIVE_ID.equals(candidate)) {
            return candidate;
        }
        if (containsNode(nodes, candidate)) {
            return candidate;
        }
        log.warn("保存节点目录时 activeNodeId 指向不存在的节点 {}，已修正为 {}", candidate, NativeNode.NATIVE_ID);
        return NativeNode.NATIVE_ID;
    }

    private static boolean containsNode(List<ProxyNode> nodes, String id) {
        for (ProxyNode node : nodes) {
            if (id.equals(node.getId())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNativeNode(ProxyNode node) {
        return NativeNode.NATIVE_ID.equals(node.getId()) || node.getSource() == NodeSource.NATIVE;
    }

    private static NodeSource parseSource(Object value) {
        String text = stringValue(value);
        if (text == null || text.trim().isEmpty()) {
            return NodeSource.MANUAL;
        }
        try {
            return NodeSource.valueOf(text.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("不支持的节点来源: " + text);
        }
    }

    private static void putIfNotNull(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof String ? (String) value : String.valueOf(value);
    }

    private static String describeException(Exception e) {
        //SnakeYAML 的 MarkedYAMLException 消息会回显出错行内容，可能包含密码/UUID/订阅 URL，日志只记录问题摘要
        if (e instanceof MarkedYAMLException) {
            MarkedYAMLException marked = (MarkedYAMLException) e;
            String problem = marked.getProblem();
            return problem == null ? "YAML 解析失败" : "YAML 解析失败: " + problem;
        }
        return e.getClass().getSimpleName()
                + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }

    private static boolean parseBoolean(Object value, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return defaultValue;
        }
        if ("true".equalsIgnoreCase(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text)) {
            return false;
        }
        throw new IllegalArgumentException("布尔值无效: " + value);
    }

    private static Integer parseInteger(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            Number number = (Number) value;
            double asDouble = number.doubleValue();
            if (asDouble != Math.rint(asDouble) || asDouble < Integer.MIN_VALUE || asDouble > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("整数值无效: " + value);
            }
            return number.intValue();
        }
        if (value instanceof String) {
            String text = ((String) value).trim();
            if (text.isEmpty()) {
                return null;
            }
            try {
                return Integer.valueOf(text);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("整数值无效: " + value);
            }
        }
        throw new IllegalArgumentException("整数值无效: " + value);
    }

    private static long parseLong(Object value, long defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number) {
            Number number = (Number) value;
            if (number instanceof Double || number instanceof Float) {
                double asDouble = number.doubleValue();
                if (asDouble != Math.rint(asDouble)) {
                    throw new IllegalArgumentException("长整数值无效: " + value);
                }
            }
            return number.longValue();
        }
        if (value instanceof String) {
            String text = ((String) value).trim();
            if (text.isEmpty()) {
                return defaultValue;
            }
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("长整数值无效: " + value);
            }
        }
        throw new IllegalArgumentException("长整数值无效: " + value);
    }

    private static final class ParsedCatalog {
        private final List<ProxyNode> nodes;
        private final List<Subscription> subscriptions;
        private final String activeNodeId;

        private ParsedCatalog(List<ProxyNode> nodes, List<Subscription> subscriptions, String activeNodeId) {
            this.nodes = nodes;
            this.subscriptions = subscriptions;
            this.activeNodeId = activeNodeId;
        }
    }
}
