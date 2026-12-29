package com.kdyzm.trojan.client.netty.web;

import com.kdyzm.trojan.client.netty.monitor.NodeApiExecutor;
import com.kdyzm.trojan.client.netty.outbound.OutboundManager;
import com.kdyzm.trojan.client.netty.proxy.NativeNode;
import com.kdyzm.trojan.client.netty.proxy.NodeCatalog;
import com.kdyzm.trojan.client.netty.proxy.NodeCatalogView;
import com.kdyzm.trojan.client.netty.proxy.NodeService;
import com.kdyzm.trojan.client.netty.proxy.ProtocolType;
import com.kdyzm.trojan.client.netty.proxy.ProxyNode;
import com.kdyzm.trojan.client.netty.proxy.SubscriptionService;
import com.kdyzm.trojan.client.netty.singbox.CoreSettingsStore;
import com.kdyzm.trojan.client.netty.singbox.CoreStatus;
import com.kdyzm.trojan.client.netty.singbox.Platform;
import com.kdyzm.trojan.client.netty.singbox.SingBoxBinaryManager;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.CharsetUtil;
import lombok.extern.slf4j.Slf4j;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;

/**
 * 节点管理 API（/api/nodes*）处理器：节点 CRUD、激活切换、订阅预览/导入/刷新/删除与内核管理。
 * 所有业务操作在 {@link NodeApiExecutor} 单线程上执行（保证串行、避免阻塞 Netty event loop），
 * 结果通过 ctx.executor() 回到客户端 event loop 写回 JSON 响应；写请求的管理头与 Origin 校验由
 * {@link AdminHttpHandler} 完成后才调用本类。日志与响应不输出节点密码、UUID 与完整订阅 URL。
 */
@Slf4j
public class NodeApiHandler {

    private static final String NODES_PREFIX = "/api/nodes";
    private static final String SUBSCRIPTIONS_PREFIX = "/api/nodes/subscriptions/";
    private static final Set<String> RESERVED_SEGMENTS = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList("active", "core", "subscriptions")));

    private final NodeService nodeService;
    private final SubscriptionService subscriptionService;
    private final OutboundManager outboundManager;
    private final SingBoxBinaryManager binaryManager;
    private final CoreSettingsStore coreSettingsStore;
    private final NodeApiExecutor executor;

    /** 解析到的二进制路径 -> 版本缓存，避免每次查询内核状态都拉起 sing-box version 进程 */
    private volatile String cachedVersionPath;
    private volatile String cachedVersion;

    public NodeApiHandler(NodeService nodeService, SubscriptionService subscriptionService,
                          OutboundManager outboundManager, SingBoxBinaryManager binaryManager,
                          CoreSettingsStore coreSettingsStore, NodeApiExecutor executor) {
        this.nodeService = nodeService;
        this.subscriptionService = subscriptionService;
        this.outboundManager = outboundManager;
        this.binaryManager = binaryManager;
        this.coreSettingsStore = coreSettingsStore;
        this.executor = executor;
    }

    /**
     * 处理 GET /api/nodes 与 GET /api/nodes/core；未匹配返回 false 由调用方继续路由。
     */
    public boolean handleGet(ChannelHandlerContext ctx, FullHttpRequest request, String path) {
        if ("/api/nodes".equals(path)) {
            submit(ctx, request.protocolVersion(), this::catalogJson);
            return true;
        }
        if ("/api/nodes/core".equals(path)) {
            submit(ctx, request.protocolVersion(),
                    () -> NodeJsonWriter.coreJson(currentCoreStatus()));
            return true;
        }
        return false;
    }

    /**
     * 处理 POST/PUT/DELETE /api/nodes* 写请求；未匹配返回 false。
     */
    public boolean handleWrite(ChannelHandlerContext ctx, FullHttpRequest request, String path,
                               HttpMethod method) {
        if (HttpMethod.POST.equals(method)) {
            return handlePost(ctx, request, path);
        }
        if (HttpMethod.PUT.equals(method)) {
            String id = nodeIdFromPath(path);
            if (id == null) {
                return false;
            }
            String body = requestBody(request);
            submit(ctx, request.protocolVersion(), () -> {
                ProxyNode node = parseNode(id, body);
                nodeService.updateNode(node);
                return catalogJson();
            });
            return true;
        }
        if (HttpMethod.DELETE.equals(method)) {
            if (path.startsWith(SUBSCRIPTIONS_PREFIX)) {
                String id = singleSegment(path.substring(SUBSCRIPTIONS_PREFIX.length()));
                if (id == null) {
                    return false;
                }
                submit(ctx, request.protocolVersion(), () -> {
                    subscriptionService.deleteSubscription(id);
                    return NodeJsonWriter.ok();
                });
                return true;
            }
            String id = nodeIdFromPath(path);
            if (id == null) {
                return false;
            }
            submit(ctx, request.protocolVersion(), () -> {
                nodeService.deleteNode(id);
                return NodeJsonWriter.ok();
            });
            return true;
        }
        return false;
    }

    private boolean handlePost(ChannelHandlerContext ctx, FullHttpRequest request, String path) {
        if ("/api/nodes".equals(path)) {
            String body = requestBody(request);
            submit(ctx, request.protocolVersion(), () -> {
                ProxyNode node = parseNode(null, body);
                nodeService.createNode(node);
                return catalogJson();
            });
            return true;
        }
        if ("/api/nodes/active".equals(path)) {
            String body = requestBody(request);
            submit(ctx, request.protocolVersion(), () -> {
                Map<String, Object> json = parseJsonObject(body);
                String id = requireString(json, "id");
                nodeService.switchActive(id);
                return catalogJson();
            });
            return true;
        }
        if ("/api/nodes/subscriptions/preview".equals(path)) {
            String body = requestBody(request);
            submit(ctx, request.protocolVersion(), () -> {
                Map<String, Object> json = parseJsonObject(body);
                String url = optionalText(json.get("url"));
                return NodeJsonWriter.preview(subscriptionService.preview(url));
            });
            return true;
        }
        if ("/api/nodes/subscriptions".equals(path)) {
            String body = requestBody(request);
            submit(ctx, request.protocolVersion(), () -> {
                Map<String, Object> json = parseJsonObject(body);
                String name = optionalText(json.get("name"));
                String url = requireString(json, "url");
                List<String> nodeKeys = parseStringList(json.get("nodeKeys"), "nodeKeys");
                boolean replaceExisting = parseBoolean(json.get("replaceExisting"), "replaceExisting", false);
                String subscriptionId = optionalText(json.get("subscriptionId"));
                return NodeJsonWriter.importResult(subscriptionService.importSubscription(
                        name, url, nodeKeys, replaceExisting, subscriptionId));
            });
            return true;
        }
        if (path.startsWith(SUBSCRIPTIONS_PREFIX) && path.endsWith("/refresh")) {
            String middle = path.substring(SUBSCRIPTIONS_PREFIX.length(),
                    path.length() - "/refresh".length());
            String id = singleSegment(middle);
            if (id == null) {
                return false;
            }
            submit(ctx, request.protocolVersion(),
                    () -> NodeJsonWriter.refreshResult(subscriptionService.refreshSubscription(id)));
            return true;
        }
        if ("/api/nodes/core/install".equals(path)) {
            String body = requestBody(request);
            submit(ctx, request.protocolVersion(), () -> {
                Map<String, Object> json = parseJsonObject(body);
                String mode = requireString(json, "mode").toLowerCase(Locale.ROOT);
                if ("path".equals(mode)) {
                    String binaryPath = requireString(json, "path");
                    coreSettingsStore.saveBinaryPath(binaryPath);
                    return NodeJsonWriter.coreJson(currentCoreStatus());
                }
                if ("download".equals(mode)) {
                    if (binaryManager == null) {
                        throw new IOException("未配置 sing-box 内核管理器");
                    }
                    binaryManager.ensureAvailable();
                    return NodeJsonWriter.coreJson(currentCoreStatus());
                }
                throw new IllegalArgumentException("不支持的安装模式: " + mode);
            });
            return true;
        }
        if ("/api/nodes/core/retry".equals(path)) {
            submit(ctx, request.protocolVersion(), () -> {
                retryActiveNodeIfNeeded();
                return NodeJsonWriter.coreJson(currentCoreStatus());
            });
            return true;
        }
        return false;
    }

    /**
     * 目录 JSON 使用与 /api/nodes/core 一致的补充内核状态（解析到的二进制路径与版本），
     * 保证节点页刷新列表与内核设置弹框显示的字段一致。
     */
    private String catalogJson() {
        NodeCatalogView view = nodeService.catalog();
        NodeCatalogView enriched = new NodeCatalogView(view.getNativeNode(), view.getCatalog(),
                currentCoreStatus());
        return NodeJsonWriter.catalog(enriched, null);
    }

    private void retryActiveNodeIfNeeded() throws IOException {
        if (outboundManager == null) {
            return;
        }
        NodeCatalogView view = nodeService.catalog();
        NodeCatalog catalog = view.getCatalog();
        if (catalog == null) {
            return;
        }
        String activeNodeId = catalog.getActiveNodeId();
        if (activeNodeId == null || NativeNode.NATIVE_ID.equals(activeNodeId)) {
            return;
        }
        ProxyNode active = findNode(catalog.getNodes(), activeNodeId);
        if (active != null) {
            outboundManager.activateNode(active);
        }
    }

    /**
     * 当前内核状态：以出站层状态为基准，补充 binaryManager 解析到的二进制路径与版本。
     */
    private CoreStatus currentCoreStatus() {
        CoreStatus base;
        try {
            base = outboundManager == null ? null : outboundManager.coreStatus();
        } catch (RuntimeException e) {
            log.warn("读取 sing-box 内核状态失败: {}", e.getMessage());
            base = null;
        }
        if (base == null) {
            base = new CoreStatus(CoreStatus.State.NOT_REQUIRED, null, null, null, null, null);
        }
        String binaryPath = base.getBinaryPath();
        String version = base.getVersion();
        Path resolved = null;
        if (binaryManager != null) {
            try {
                resolved = binaryManager.resolve();
            } catch (RuntimeException e) {
                log.debug("解析 sing-box 二进制路径失败: {}", e.getMessage());
            }
        }
        if (resolved != null) {
            //以当前解析到的二进制为准，路径变化时重新读取版本，避免展示旧路径的版本号
            String resolvedPath = resolved.toString();
            binaryPath = resolvedPath;
            version = cachedVersion(resolvedPath);
        }
        String platform = base.getPlatformId();
        if (platform == null) {
            try {
                platform = Platform.detect().id();
            } catch (RuntimeException e) {
                platform = null;
            }
        }
        return new CoreStatus(base.getState(), platform, binaryPath, version, base.getError(),
                base.getLocalPort());
    }

    /** 按路径缓存 sing-box 版本，读取失败返回 null 且不抛异常 */
    private String cachedVersion(String resolvedPath) {
        String cachedPath = cachedVersionPath;
        if (resolvedPath.equals(cachedPath)) {
            return cachedVersion;
        }
        if (binaryManager == null) {
            return null;
        }
        String resolvedVersion;
        try {
            resolvedVersion = binaryManager.version();
        } catch (RuntimeException e) {
            log.debug("读取 sing-box 版本失败: {}", e.getClass().getSimpleName());
            resolvedVersion = null;
        }
        cachedVersionPath = resolvedPath;
        cachedVersion = resolvedVersion;
        return resolvedVersion;
    }

    // ------------------------------------------------------------ JSON parsing

    private ProxyNode parseNode(String idFromPath, String body) {
        Map<String, Object> root = parseJsonObject(body);
        Map<String, Object> fields = root;
        Object nested = root.get("fields");
        if (nested instanceof Map) {
            fields = stringKeyMap((Map<?, ?>) nested);
        }
        String id = idFromPath != null ? idFromPath : optionalText(value(root, fields, "id"));
        String name = optionalText(value(root, fields, "name"));
        Object protocolValue = value(root, fields, "protocol");
        if (protocolValue == null || String.valueOf(protocolValue).trim().isEmpty()) {
            throw new IllegalArgumentException("节点协议不能为空");
        }
        ProtocolType protocol = ProtocolType.parse(String.valueOf(protocolValue));
        String server = optionalText(value(root, fields, "server"));
        int port = parsePort(value(root, fields, "port"));

        ProxyNode.ProxyNodeBuilder builder = ProxyNode.builder()
                .id(id)
                .name(name)
                .protocol(protocol)
                .server(server)
                .port(port)
                .sni(optionalText(value(root, fields, "sni")))
                .allowInsecure(parseBoolean(value(root, fields, "allowInsecure"), "allowInsecure", false))
                .alpn(optionalText(value(root, fields, "alpn")));
        switch (protocol) {
            case VLESS:
                builder.uuid(credential(value(root, fields, "uuid")))
                        .flow(optionalText(value(root, fields, "flow")))
                        .transport(optionalText(value(root, fields, "transport")))
                        .security(optionalText(value(root, fields, "security")))
                        .fingerprint(optionalText(value(root, fields, "fingerprint")))
                        .publicKey(credential(value(root, fields, "publicKey")))
                        .shortId(credential(value(root, fields, "shortId")))
                        .wsPath(optionalText(value(root, fields, "wsPath")))
                        .wsHost(optionalText(value(root, fields, "wsHost")));
                break;
            case HYSTERIA2:
                builder.password(credential(value(root, fields, "password")))
                        .obfsType(optionalText(value(root, fields, "obfsType")))
                        .obfsPassword(credential(value(root, fields, "obfsPassword")))
                        .upMbps(parseNullableInteger(value(root, fields, "upMbps"), "upMbps"))
                        .downMbps(parseNullableInteger(value(root, fields, "downMbps"), "downMbps"))
                        .portHopping(optionalText(value(root, fields, "portHopping")))
                        .pinSha256(credential(value(root, fields, "pinSha256")));
                break;
            case TROJAN:
                builder.password(credential(value(root, fields, "password")));
                break;
            default:
                throw new IllegalArgumentException("不支持的节点协议: " + protocol);
        }
        return builder.build();
    }

    private static Map<String, Object> parseJsonObject(String body) {
        if (body == null || body.trim().isEmpty()) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        Object loaded;
        try {
            loaded = new Yaml(new SafeConstructor()).load(body);
        } catch (YAMLException e) {
            throw new IllegalArgumentException("请求体不是合法的 JSON");
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("请求体不是合法的 JSON");
        }
        if (!(loaded instanceof Map)) {
            throw new IllegalArgumentException("请求体必须是 JSON 对象");
        }
        return stringKeyMap((Map<?, ?>) loaded);
    }

    private static Map<String, Object> stringKeyMap(Map<?, ?> raw) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            result.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return result;
    }

    private static Object value(Map<String, Object> root, Map<String, Object> fields, String key) {
        if (fields != root && fields.containsKey(key) && fields.get(key) != null) {
            return fields.get(key);
        }
        return root.get(key);
    }

    private static String requireString(Map<String, Object> json, String key) {
        String value = optionalText(json.get(key));
        if (value == null) {
            throw new IllegalArgumentException("缺少字段: " + key);
        }
        return value;
    }

    private static String optionalText(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    /** 凭据类字段保留原始字符（仅去除首尾空白判断空值），避免改写密码/UUID */
    private static String credential(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.trim().isEmpty() ? null : text;
    }

    private static int parsePort(Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Number) {
            Number number = (Number) value;
            double asDouble = number.doubleValue();
            if (asDouble != Math.rint(asDouble)
                    || asDouble < Integer.MIN_VALUE || asDouble > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("端口格式无效");
            }
            return number.intValue();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return 0;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("端口格式无效");
        }
    }

    private static Integer parseNullableInteger(Object value, String field) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            Number number = (Number) value;
            double asDouble = number.doubleValue();
            if (asDouble != Math.rint(asDouble)
                    || asDouble < Integer.MIN_VALUE || asDouble > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(field + " 必须是整数");
            }
            return number.intValue();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Integer.valueOf(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(field + " 必须是整数");
        }
    }

    private static boolean parseBoolean(Object value, String field, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue() != 0;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return defaultValue;
        }
        if ("true".equalsIgnoreCase(text) || "1".equals(text) || "on".equalsIgnoreCase(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text) || "0".equals(text) || "off".equalsIgnoreCase(text)) {
            return false;
        }
        throw new IllegalArgumentException(field + " 必须是布尔值");
    }

    private static List<String> parseStringList(Object value, String field) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof List)) {
            throw new IllegalArgumentException(field + " 必须是数组");
        }
        List<String> result = new ArrayList<String>();
        for (Object item : (List<?>) value) {
            if (item == null) {
                continue;
            }
            result.add(String.valueOf(item));
        }
        return result;
    }

    private static String requestBody(FullHttpRequest request) {
        if (request == null || request.content() == null) {
            return "";
        }
        return request.content().toString(CharsetUtil.UTF_8);
    }

    // ------------------------------------------------------------ routing helpers

    /** 解析 /api/nodes/{id} 中的 id；含额外路径段或保留段时返回 null */
    private static String nodeIdFromPath(String path) {
        if (path == null || !path.startsWith(NODES_PREFIX + "/")) {
            return null;
        }
        String id = singleSegment(path.substring(NODES_PREFIX.length() + 1));
        if (id == null || RESERVED_SEGMENTS.contains(id)) {
            return null;
        }
        return id;
    }

    private static String singleSegment(String segment) {
        if (segment == null || segment.isEmpty() || segment.indexOf('/') >= 0) {
            return null;
        }
        return segment;
    }

    private static ProxyNode findNode(List<ProxyNode> nodes, String id) {
        if (nodes == null) {
            return null;
        }
        for (ProxyNode node : nodes) {
            if (id.equals(node.getId())) {
                return node;
            }
        }
        return null;
    }

    // ------------------------------------------------------------ async execution & responses

    private interface JsonTask {
        String run() throws Exception;
    }

    /**
     * 提交任务到单线程执行器：任务内完成业务调用与 JSON 构造，结果回到客户端 event loop 写回。
     * 执行器拒绝（队列满/已关闭）时直接在当前线程返回 503。
     */
    private void submit(ChannelHandlerContext ctx, HttpVersion version, JsonTask task) {
        if (executor == null) {
            executeOnEventLoop(ctx, () -> respondError(ctx, version,
                    new RejectedExecutionException("节点 API 执行器未配置")));
            return;
        }
        try {
            executor.submit(() -> {
                final String json;
                try {
                    json = task.run();
                } catch (Throwable error) {
                    executeOnEventLoop(ctx, () -> respondError(ctx, version, error));
                    return;
                }
                executeOnEventLoop(ctx, () -> respondJson(ctx, version, HttpResponseStatus.OK, json));
            });
        } catch (RejectedExecutionException e) {
            respondJson(ctx, version, HttpResponseStatus.SERVICE_UNAVAILABLE,
                    NodeJsonWriter.error("管理任务队列已满或服务正在关闭，请稍后重试"));
        }
    }

    private void executeOnEventLoop(ChannelHandlerContext ctx, Runnable action) {
        try {
            ctx.executor().execute(action);
        } catch (RejectedExecutionException e) {
            log.debug("客户端连接已关闭，丢弃节点 API 响应");
        }
    }

    private void respondError(ChannelHandlerContext ctx, HttpVersion version, Throwable error) {
        HttpResponseStatus status;
        if (error instanceof IllegalArgumentException) {
            status = HttpResponseStatus.BAD_REQUEST;
        } else if (error instanceof IllegalStateException) {
            status = HttpResponseStatus.CONFLICT;
        } else if (error instanceof IOException) {
            status = HttpResponseStatus.BAD_GATEWAY;
        } else if (error instanceof RejectedExecutionException) {
            status = HttpResponseStatus.SERVICE_UNAVAILABLE;
        } else {
            status = HttpResponseStatus.INTERNAL_SERVER_ERROR;
        }
        String message = errorMessage(error);
        if (status.code() >= 500 && !(error instanceof IOException)) {
            //只记录异常类型，避免未知异常消息夹带节点凭据
            log.warn("节点 API 内部错误: {}", error.getClass().getSimpleName());
        }
        respondJson(ctx, version, status, NodeJsonWriter.error(message));
    }

    private String errorMessage(Throwable error) {
        if (error == null) {
            return "未知错误";
        }
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return error.getClass().getSimpleName();
        }
        return message;
    }

    private void respondJson(ChannelHandlerContext ctx, HttpVersion version, HttpResponseStatus status,
                             String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        FullHttpResponse response = new DefaultFullHttpResponse(version, status,
                Unpooled.wrappedBuffer(body));
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, "application/json; charset=UTF-8");
        response.headers().setInt(HttpHeaderNames.CONTENT_LENGTH, body.length);
        response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
        ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
    }
}
