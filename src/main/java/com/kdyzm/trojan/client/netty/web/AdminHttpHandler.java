package com.kdyzm.trojan.client.netty.web;

import com.kdyzm.trojan.client.netty.geo.GeoAdmin;
import com.kdyzm.trojan.client.netty.monitor.JvmJsonWriter;
import com.kdyzm.trojan.client.netty.monitor.JvmMetricsCollector;
import com.kdyzm.trojan.client.netty.monitor.MonitorJsonWriter;
import com.kdyzm.trojan.client.netty.monitor.TrafficMonitor;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.routing.RuleParseException;
import com.kdyzm.trojan.client.netty.rules.ConfigExecutor;
import com.kdyzm.trojan.client.netty.rules.RoutingRegistry;
import com.kdyzm.trojan.client.netty.rules.RulesStore;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.util.CharsetUtil;
import io.netty.util.NetUtil;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

@Slf4j
@ChannelHandler.Sharable
public class AdminHttpHandler extends SimpleChannelInboundHandler<FullHttpRequest> {

    private static final String ADMIN_HEADER = "X-Routing-Admin";
    private static final byte[] MONITOR_FALLBACK = "<html><body>monitor.html 加载失败</body></html>"
            .getBytes(StandardCharsets.UTF_8);
    private static final byte[] CONFIG_FALLBACK = "<html><body>config.html 加载失败</body></html>"
            .getBytes(StandardCharsets.UTF_8);
    private static final byte[] NODES_FALLBACK = "<html><body>nodes.html 加载失败</body></html>"
            .getBytes(StandardCharsets.UTF_8);

    private final TrafficMonitor monitor;
    private final JvmMetricsCollector jvmMetrics;
    private final Executor jvmApiExecutor;
    private final RulesStore rulesStore;
    private final GeoAdmin geoAdmin;
    private final ConfigExecutor configExecutor;
    private final RoutingRegistry registry;
    private final NodeApiHandler nodeApiHandler;

    public AdminHttpHandler(TrafficMonitor monitor, JvmMetricsCollector jvmMetrics, Executor jvmApiExecutor,
                            RulesStore rulesStore, GeoAdmin geoAdmin,
                            ConfigExecutor configExecutor, RoutingRegistry registry) {
        this(monitor, jvmMetrics, jvmApiExecutor, rulesStore, geoAdmin, configExecutor, registry, null);
    }

    public AdminHttpHandler(TrafficMonitor monitor, JvmMetricsCollector jvmMetrics, Executor jvmApiExecutor,
                            RulesStore rulesStore, GeoAdmin geoAdmin,
                            ConfigExecutor configExecutor, RoutingRegistry registry,
                            NodeApiHandler nodeApiHandler) {
        this.monitor = monitor;
        this.jvmMetrics = jvmMetrics;
        this.jvmApiExecutor = jvmApiExecutor;
        this.rulesStore = rulesStore;
        this.geoAdmin = geoAdmin;
        this.configExecutor = configExecutor;
        this.registry = registry;
        this.nodeApiHandler = nodeApiHandler;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
        if (!request.decoderResult().isSuccess()) {
            respond(ctx, request.protocolVersion(), HttpResponseStatus.BAD_REQUEST, "bad request", "text/plain");
            return;
        }
        //防 DNS rebinding：攻击者域名可解析到 127.0.0.1 从而变成同源，所有路由（含只读接口）都必须校验 Host
        if (!isHostAllowed(request)) {
            respond(ctx, request.protocolVersion(), HttpResponseStatus.FORBIDDEN,
                    "forbidden: invalid or disallowed Host header", "text/plain");
            return;
        }
        String path = new QueryStringDecoder(request.uri()).path();
        HttpMethod method = request.method();

        if (HttpMethod.GET.equals(method)) {
            if ("/".equals(path)) {
                respondBytes(ctx, request.protocolVersion(), HttpResponseStatus.OK,
                        StaticResources.load("/monitor.html", MONITOR_FALLBACK), "text/html; charset=UTF-8");
                return;
            }
            if ("/config".equals(path)) {
                respondBytes(ctx, request.protocolVersion(), HttpResponseStatus.OK,
                        StaticResources.load("/config.html", CONFIG_FALLBACK), "text/html; charset=UTF-8");
                return;
            }
            if ("/nodes".equals(path)) {
                respondBytes(ctx, request.protocolVersion(), HttpResponseStatus.OK,
                        StaticResources.load("/nodes.html", NODES_FALLBACK), "text/html; charset=UTF-8");
                return;
            }
            if (("/api/nodes".equals(path) || path.startsWith("/api/nodes/"))
                    && nodeApiHandler != null && nodeApiHandler.handleGet(ctx, request, path)) {
                return;
            }
            if ("/api/connections".equals(path)) {
                String json = MonitorJsonWriter.writeConnections(monitor.snapshot());
                respond(ctx, request.protocolVersion(), HttpResponseStatus.OK, json, "application/json; charset=UTF-8");
                return;
            }
            if ("/api/jvm/summary".equals(path)) {
                final HttpVersion version = request.protocolVersion();
                respondJvmJson(ctx, version,
                        () -> JvmJsonWriter.summary(jvmMetrics.summary(),
                                java.util.TimeZone.getDefault().getID()));
                return;
            }
            if ("/api/jvm/series".equals(path)) {
                final HttpVersion version = request.protocolVersion();
                final String window = first(new QueryStringDecoder(request.uri()).parameters(), "window");
                respondJvmJson(ctx, version, () -> JvmJsonWriter.series(jvmMetrics.series(window)));
                return;
            }
            if ("/api/rules".equals(path)) {
                respond(ctx, request.protocolVersion(), HttpResponseStatus.OK,
                        rulesStore.currentRuleLines(), "text/plain; charset=UTF-8");
                return;
            }
            if ("/api/settings".equals(path)) {
                respond(ctx, request.protocolVersion(), HttpResponseStatus.OK,
                        AdminJsonWriter.settings(registry.current()), "application/json; charset=UTF-8");
                return;
            }
            if ("/api/geo/codes".equals(path)) {
                respond(ctx, request.protocolVersion(), HttpResponseStatus.OK,
                        AdminJsonWriter.geoCodes(registry.current().getGeoData()),
                        "application/json; charset=UTF-8");
                return;
            }
            if ("/api/geo/settings".equals(path)) {
                respond(ctx, request.protocolVersion(), HttpResponseStatus.OK,
                        AdminJsonWriter.geoDownloadSettings(geoAdmin.downloadSettings(),
                                geoAdmin.localProxyUrl()),
                        "application/json; charset=UTF-8");
                return;
            }
            if ("/api/geo/history".equals(path)) {
                QueryStringDecoder query = new QueryStringDecoder(request.uri());
                String limitValue = first(query.parameters(), "limit");
                int limit = 50;
                if (limitValue != null) {
                    try {
                        limit = Integer.parseInt(limitValue);
                    } catch (NumberFormatException ignored) {
                        limit = 50;
                    }
                }
                respond(ctx, request.protocolVersion(), HttpResponseStatus.OK,
                        AdminJsonWriter.geoHistory(geoAdmin.updateHistory(limit)),
                        "application/json; charset=UTF-8");
                return;
            }
            if ("/api/geo/schedule/preview".equals(path)) {
                handleGeoSchedulePreview(ctx, request);
                return;
            }
            if ("/api/geo/schedule".equals(path)) {
                //不在 worker 线程上额外计算下次运行列表；弹框按需调用预览接口
                com.kdyzm.trojan.client.netty.geo.GeoUpdateSchedule schedule = geoAdmin.updateSchedule();
                respond(ctx, request.protocolVersion(), HttpResponseStatus.OK,
                        AdminJsonWriter.geoSchedule(schedule, geoAdmin.lastSuccessMillis(),
                                geoAdmin.nextRunMillis(), java.util.TimeZone.getDefault().getID()),
                        "application/json; charset=UTF-8");
                return;
            }
            if ("/api/status".equals(path)) {
                respond(ctx, request.protocolVersion(), HttpResponseStatus.OK,
                        AdminJsonWriter.status(rulesStore.state(), geoAdmin.status()),
                        "application/json; charset=UTF-8");
                return;
            }
            if (path.startsWith("/api/")) {
                respond(ctx, request.protocolVersion(), HttpResponseStatus.METHOD_NOT_ALLOWED,
                        "method not allowed", "text/plain");
                return;
            }
            respond(ctx, request.protocolVersion(), HttpResponseStatus.NOT_FOUND, "not found", "text/plain");
            return;
        }

        if (HttpMethod.POST.equals(method) || HttpMethod.PUT.equals(method)
                || HttpMethod.DELETE.equals(method)) {
            if (!isAdminWriteAllowed(request)) {
                respond(ctx, request.protocolVersion(), HttpResponseStatus.FORBIDDEN,
                        "forbidden: missing admin header or cross-origin request", "text/plain");
                return;
            }
            if ("/api/nodes".equals(path) || path.startsWith("/api/nodes/")) {
                if (nodeApiHandler != null
                        && nodeApiHandler.handleWrite(ctx, request, path, method)) {
                    return;
                }
                respondJsonError(ctx, request.protocolVersion(), HttpResponseStatus.METHOD_NOT_ALLOWED,
                        "method not allowed");
                return;
            }
            if (!HttpMethod.POST.equals(method)) {
                respond(ctx, request.protocolVersion(), HttpResponseStatus.METHOD_NOT_ALLOWED,
                        "method not allowed", "text/plain");
                return;
            }
            if ("/api/rules".equals(path)) {
                handleSaveRules(ctx, request);
                return;
            }
            if ("/api/settings".equals(path)) {
                handleSaveSettings(ctx, request);
                return;
            }
            if ("/api/geo/update".equals(path)) {
                handleGeoUpdate(ctx, request);
                return;
            }
            if ("/api/geo/settings".equals(path)) {
                handleGeoSettings(ctx, request);
                return;
            }
            if ("/api/geo/schedule".equals(path)) {
                handleGeoSchedule(ctx, request);
                return;
            }
            respond(ctx, request.protocolVersion(), HttpResponseStatus.METHOD_NOT_ALLOWED,
                    "method not allowed", "text/plain");
            return;
        }

        respond(ctx, request.protocolVersion(), HttpResponseStatus.METHOD_NOT_ALLOWED,
                "method not allowed", "text/plain");
    }

    private void handleSaveRules(ChannelHandlerContext ctx, FullHttpRequest request) {
        final String body = request.content().toString(CharsetUtil.UTF_8);
        final HttpVersion version = request.protocolVersion();
        final RoutingSettings settings = rulesStore.currentSettings();
        boolean accepted = configExecutor.submit(() -> {
            rulesStore.save(body, settings);
            return null;
        }, ctx.executor(),
                ignored -> respond(ctx, version, HttpResponseStatus.OK, "OK", "text/plain"),
                error -> respondError(ctx, version, error));
        if (!accepted) {
            respond(ctx, version, HttpResponseStatus.CONFLICT, "busy", "text/plain");
        }
    }

    private void handleSaveSettings(ChannelHandlerContext ctx, FullHttpRequest request) {
        final HttpVersion version = request.protocolVersion();
        QueryStringDecoder decoder = new QueryStringDecoder(
                request.content().toString(CharsetUtil.UTF_8), false);
        Map<String, List<String>> params = decoder.parameters();
        String mode = first(params, "mode");
        String finalValue = first(params, "final");
        String strategy = first(params, "domainStrategy");
        final RoutingSettings settings;
        try {
            settings = RoutingSettings.parse(mode, finalValue, strategy, rulesStore.currentSettings());
        } catch (IllegalArgumentException e) {
            respond(ctx, version, HttpResponseStatus.BAD_REQUEST, e.getMessage(), "text/plain");
            return;
        }
        final String rules = rulesStore.currentRuleLines();
        boolean accepted = configExecutor.submit(() -> {
            rulesStore.save(rules, settings);
            return null;
        }, ctx.executor(),
                ignored -> respond(ctx, version, HttpResponseStatus.OK, "OK", "text/plain"),
                error -> respondError(ctx, version, error));
        if (!accepted) {
            respond(ctx, version, HttpResponseStatus.CONFLICT, "busy", "text/plain");
        }
    }

    private void handleGeoUpdate(ChannelHandlerContext ctx, FullHttpRequest request) {
        boolean accepted = geoAdmin.updateNow();
        respond(ctx, request.protocolVersion(),
                accepted ? HttpResponseStatus.ACCEPTED : HttpResponseStatus.CONFLICT,
                accepted ? "started" : "busy", "text/plain");
    }

    private void handleGeoSettings(ChannelHandlerContext ctx, FullHttpRequest request) {
        final HttpVersion version = request.protocolVersion();
        QueryStringDecoder decoder = new QueryStringDecoder(
                request.content().toString(CharsetUtil.UTF_8), false);
        Map<String, List<String>> params = decoder.parameters();
        String clearValue = first(params, "clearPassword");
        final boolean clear = "1".equals(clearValue) || "true".equalsIgnoreCase(clearValue);
        final String mode = first(params, "mode");
        final String proxyUrl = first(params, "proxyUrl");
        final String username = first(params, "proxyUsername");
        final String password = first(params, "proxyPassword");
        //与规则/设置保存一致：磁盘写入放到 config-executor，避免阻塞 event loop 上的其他管理请求
        boolean accepted = configExecutor.submit(() -> {
            geoAdmin.saveDownloadSettings(mode, proxyUrl, username, password, clear);
            return null;
        }, ctx.executor(),
                ignored -> respond(ctx, version, HttpResponseStatus.OK, "OK", "text/plain"),
                error -> respondError(ctx, version, error));
        if (!accepted) {
            respond(ctx, version, HttpResponseStatus.CONFLICT, "busy", "text/plain");
        }
    }

    private void handleGeoSchedulePreview(ChannelHandlerContext ctx, FullHttpRequest request) {
        //预览是计算型接口：要求管理头，阻止跨站页面用简单 GET 反复触发
        if (!"1".equals(request.headers().get(ADMIN_HEADER))) {
            respond(ctx, request.protocolVersion(), HttpResponseStatus.FORBIDDEN,
                    "forbidden: missing admin header", "text/plain");
            return;
        }
        QueryStringDecoder query = new QueryStringDecoder(request.uri());
        String cron = first(query.parameters(), "cron");
        String countValue = first(query.parameters(), "count");
        int count = 5;
        if (countValue != null) {
            try {
                count = Integer.parseInt(countValue);
            } catch (NumberFormatException ignored) {
                count = 5;
            }
        }
        try {
            respond(ctx, request.protocolVersion(), HttpResponseStatus.OK,
                    AdminJsonWriter.times(geoAdmin.previewRuns(cron, count)),
                    "application/json; charset=UTF-8");
        } catch (RuntimeException e) {
            respond(ctx, request.protocolVersion(), HttpResponseStatus.BAD_REQUEST,
                    errorMessage(e), "text/plain");
        }
    }

    private void handleGeoSchedule(ChannelHandlerContext ctx, FullHttpRequest request) {
        final HttpVersion version = request.protocolVersion();
        QueryStringDecoder decoder = new QueryStringDecoder(
                request.content().toString(CharsetUtil.UTF_8), false);
        Map<String, List<String>> params = decoder.parameters();
        String enabledValue = first(params, "enabled");
        final boolean enabled = "1".equals(enabledValue) || "true".equalsIgnoreCase(enabledValue);
        final String cron = first(params, "cron");
        boolean accepted = configExecutor.submit(() -> {
            geoAdmin.saveUpdateSchedule(enabled, cron);
            return null;
        }, ctx.executor(),
                ignored -> respond(ctx, version, HttpResponseStatus.OK, "OK", "text/plain"),
                error -> respondError(ctx, version, error));
        if (!accepted) {
            respond(ctx, version, HttpResponseStatus.CONFLICT, "busy", "text/plain");
        }
    }

    private String first(Map<String, List<String>> params, String key) {
        List<String> values = params.get(key);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    /**
     * 只允许 localhost、回环地址或任意 IP 字面量访问管理页。
     * 不做来源 IP 限制（局域网 IP 字面量仍可用），但拒绝域名，避免 DNS rebinding 绕过同源检查。
     */
    private boolean isHostAllowed(FullHttpRequest request) {
        String host = request.headers().get(HttpHeaderNames.HOST);
        if (host == null || host.trim().isEmpty()) {
            return false;
        }
        String hostOnly = stripPort(host.trim());
        if (hostOnly.isEmpty()) {
            return false;
        }
        String lower = hostOnly.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lower) || "127.0.0.1".equals(lower) || "::1".equals(lower)) {
            return true;
        }
        return NetUtil.isValidIpV4Address(hostOnly) || NetUtil.isValidIpV6Address(hostOnly);
    }

    private String stripPort(String host) {
        if (host.startsWith("[")) {
            //IPv6 字面量 [::1]:port
            int close = host.indexOf(']');
            if (close < 0) {
                return "";
            }
            String rest = host.substring(close + 1);
            if (!rest.isEmpty() && !rest.startsWith(":")) {
                return "";
            }
            return host.substring(1, close);
        }
        if (NetUtil.isValidIpV6Address(host)) {
            //不带端口的裸 IPv6，如 ::1
            return host;
        }
        int colon = host.lastIndexOf(':');
        return colon < 0 ? host : host.substring(0, colon);
    }

    private boolean isAdminWriteAllowed(FullHttpRequest request) {
        if (!"1".equals(request.headers().get(ADMIN_HEADER))) {
            return false;
        }
        String origin = request.headers().get(HttpHeaderNames.ORIGIN);
        if (origin == null || origin.isEmpty()) {
            return true;
        }
        String host = request.headers().get(HttpHeaderNames.HOST);
        if (host == null || host.isEmpty()) {
            return false;
        }
        return origin.equals("http://" + host) || origin.equals("https://" + host);
    }

    /**
     * JVM 指标计算与序列化放到独立执行器，完成后回到该 channel 的 event loop 写响应，
     * 避免 JMX 读取和窗口聚合占用代理共用的 Netty worker 线程。
     */
    private void respondJvmJson(ChannelHandlerContext ctx, HttpVersion version, Supplier<String> supplier) {
        try {
            jvmApiExecutor.execute(() -> {
                final String json;
                try {
                    json = supplier.get();
                } catch (RuntimeException e) {
                    ctx.executor().execute(() -> respondError(ctx, version, e));
                    return;
                }
                ctx.executor().execute(() -> respond(ctx, version, HttpResponseStatus.OK,
                        json, "application/json; charset=UTF-8"));
            });
        } catch (RejectedExecutionException e) {
            respond(ctx, version, HttpResponseStatus.SERVICE_UNAVAILABLE, "busy", "text/plain");
        }
    }

    private void respondError(ChannelHandlerContext ctx, HttpVersion version, Throwable error) {
        String message = errorMessage(error);
        if (error instanceof RuleParseException) {
            respond(ctx, version, HttpResponseStatus.BAD_REQUEST, message, "text/plain");
        } else if (error instanceof IOException) {
            respond(ctx, version, HttpResponseStatus.INTERNAL_SERVER_ERROR, message, "text/plain");
        } else {
            respond(ctx, version, HttpResponseStatus.BAD_REQUEST, message, "text/plain");
        }
    }

    /** 节点 API 路由未匹配时的 JSON 错误响应，保持节点页统一解析 error 字段 */
    private void respondJsonError(ChannelHandlerContext ctx, HttpVersion version,
                                  HttpResponseStatus status, String message) {
        respond(ctx, version, status,
                NodeJsonWriter.error(message),
                "application/json; charset=UTF-8");
    }

    /** 部分 JDK 异常（如 NoSuchElementException）的 message 为 null，不能直接拿去写响应体 */
    private String errorMessage(Throwable error) {
        if (error == null) {
            return "unknown error";
        }
        String message = error.getMessage();
        return message == null || message.isEmpty() ? error.getClass().getSimpleName() : message;
    }

    private void respond(ChannelHandlerContext ctx, HttpVersion version, HttpResponseStatus status,
                         String body, String contentType) {
        respondBytes(ctx, version, status, body.getBytes(StandardCharsets.UTF_8), contentType);
    }

    private void respondBytes(ChannelHandlerContext ctx, HttpVersion version, HttpResponseStatus status,
                              byte[] body, String contentType) {
        FullHttpResponse response = new DefaultFullHttpResponse(version, status, Unpooled.wrappedBuffer(body));
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, contentType);
        response.headers().setInt(HttpHeaderNames.CONTENT_LENGTH, body.length);
        response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
        ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        if (cause instanceof TooLongFrameException) {
            respond(ctx, HttpVersion.HTTP_1_1, HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE,
                    "request too large", "text/plain");
        } else {
            log.warn("管理 HTTP 请求异常: {}", cause.getMessage());
            ctx.close();
        }
    }
}
