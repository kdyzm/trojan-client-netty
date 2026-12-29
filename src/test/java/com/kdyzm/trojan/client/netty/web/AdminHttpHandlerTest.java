package com.kdyzm.trojan.client.netty.web;

import com.kdyzm.trojan.client.netty.geo.GeoAdmin;
import com.kdyzm.trojan.client.netty.geo.GeoDownloadSettings;
import com.kdyzm.trojan.client.netty.geo.GeoFileStatus;
import com.kdyzm.trojan.client.netty.geo.GeoStatus;
import com.kdyzm.trojan.client.netty.geo.GeoUpdateRecord;
import com.kdyzm.trojan.client.netty.geo.GeoUpdateSchedule;
import com.kdyzm.trojan.client.netty.monitor.JvmMetricsCollector;
import com.kdyzm.trojan.client.netty.monitor.TrafficCounter;
import com.kdyzm.trojan.client.netty.monitor.TrafficMonitor;
import com.kdyzm.trojan.client.netty.routing.RoutingDecision;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.rules.ConfigExecutor;
import com.kdyzm.trojan.client.netty.rules.RoutingRegistry;
import com.kdyzm.trojan.client.netty.rules.RulesStore;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.CharsetUtil;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class AdminHttpHandlerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static final class FakeGeoAdmin implements GeoAdmin {
        private GeoDownloadSettings settings = GeoDownloadSettings.direct();
        private java.util.List<GeoUpdateRecord> history = Collections.emptyList();
        private GeoUpdateSchedule schedule = new GeoUpdateSchedule(true, "0 0 3 * * ?");
        private long nextRunMillis;

        @Override
        public GeoStatus status() {
            return new GeoStatus(false, null, 0L,
                    new GeoFileStatus("geoip.dat", "/data/geoip.dat",
                            "https://example.test/geoip.dat", true, 10L, 0L, null),
                    new GeoFileStatus("geosite.dat", "/data/geosite.dat",
                            "https://example.test/geosite.dat", true, 20L, 0L, null),
                    Collections.<String>emptySet(), Collections.<String>emptySet());
        }

        @Override
        public boolean updateNow() {
            return true;
        }

        @Override
        public GeoDownloadSettings downloadSettings() {
            return settings;
        }

        @Override
        public void saveDownloadSettings(String mode, String proxyUrl, String username,
                                         String password, boolean clearPassword) {
            String effective = clearPassword || password == null || password.isEmpty()
                    ? "" : password;
            settings = new GeoDownloadSettings(GeoDownloadSettings.Mode.parse(mode),
                    proxyUrl, username, effective);
        }

        @Override
        public java.util.List<GeoUpdateRecord> updateHistory(int limit) {
            return history;
        }

        @Override
        public String localProxyUrl() {
            return "http://127.0.0.1:10809";
        }

        @Override
        public GeoUpdateSchedule updateSchedule() {
            return schedule;
        }

        @Override
        public void saveUpdateSchedule(boolean enabled, String cron) {
            schedule = new GeoUpdateSchedule(enabled, cron);
            nextRunMillis = enabled ? previewRuns(cron, 1).get(0) : 0L;
        }

        @Override
        public long nextRunMillis() {
            return nextRunMillis;
        }

        @Override
        public long lastSuccessMillis() {
            return 1764200000000L;
        }

        @Override
        public java.util.List<Long> previewRuns(String cron, int count) {
            com.kdyzm.trojan.client.netty.geo.cron.CronExpression expression =
                    GeoUpdateSchedule.parse(cron);
            java.util.List<Long> times = new java.util.ArrayList<>();
            java.util.Date cursor = new java.util.Date();
            for (int i = 0; i < (count <= 0 ? 5 : count); i++) {
                try {
                    cursor = expression.getNextValidTimeAfter(cursor);
                } catch (RuntimeException e) {
                    throw new IllegalArgumentException("Cron 表达式没有有效的运行时间");
                }
                if (cursor == null) {
                    break;
                }
                times.add(cursor.getTime());
            }
            if (times.isEmpty()) {
                throw new IllegalArgumentException("Cron 表达式没有有效的运行时间");
            }
            return times;
        }
    }

    private static final class Fixture {
        private final ConfigExecutor executor = new ConfigExecutor();
        private final RoutingRegistry registry = new RoutingRegistry();
        private final RulesStore store;
        private final FakeGeoAdmin geoAdmin;
        private final JvmMetricsCollector jvmMetrics = new JvmMetricsCollector();
        private final AdminHttpHandler handler;

        private Fixture(File root) throws Exception {
            store = new RulesStore(new File(root, "rules.yml"), new File(root, "none.txt"),
                    RoutingSettings.defaults(), registry);
            store.initialize();
            TrafficMonitor monitor = new TrafficMonitor();
            TrafficCounter counter = monitor.createCounter("127.0.0.1:9999");
            counter.setTarget("socks5", RoutingDecision.PROXY, "example.com", 443);
            geoAdmin = new FakeGeoAdmin();
            handler = new AdminHttpHandler(monitor, jvmMetrics, Runnable::run,
                    store, geoAdmin, executor, registry, null);
        }
    }

    private FullHttpResponse request(AdminHttpHandler handler, FullHttpRequest request) throws Exception {
        EmbeddedChannel channel = new EmbeddedChannel(handler);
        try {
            channel.writeInbound(request);
            long deadline = System.currentTimeMillis() + 3000;
            FullHttpResponse response = null;
            while (response == null && System.currentTimeMillis() < deadline) {
                channel.runPendingTasks();
                response = channel.readOutbound();
                if (response == null) {
                    Thread.sleep(10);
                }
            }
            assertNotNull("等待响应超时", response);
            channel.runPendingTasks();
            return response;
        } finally {
        }
    }

    private FullHttpRequest get(String uri) {
        DefaultFullHttpRequest request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, uri);
        request.headers().set("Host", "127.0.0.1:10810");
        return request;
    }

    private FullHttpRequest getAdmin(String uri) {
        FullHttpRequest request = get(uri);
        request.headers().set("X-Routing-Admin", "1");
        return request;
    }

    private FullHttpRequest post(String uri, String body, boolean withAdminHeader) {
        DefaultFullHttpRequest request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1,
                HttpMethod.POST, uri,
                io.netty.buffer.Unpooled.copiedBuffer(body, CharsetUtil.UTF_8));
        request.headers().set("Host", "127.0.0.1:10810");
        if (withAdminHeader) {
            request.headers().set("X-Routing-Admin", "1");
        }
        return request;
    }

    private FullHttpRequest withHost(FullHttpRequest request, String host) {
        request.headers().set("Host", host);
        return request;
    }

    @Test
    public void testIndexAndConfigPages() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse index = request(fixture.handler, get("/"));
        assertEquals(HttpResponseStatus.OK, index.status());
        assertTrue(index.content().toString(CharsetUtil.UTF_8).contains("连接监控"));
        index.release();

        FullHttpResponse config = request(fixture.handler, get("/config"));
        assertEquals(HttpResponseStatus.OK, config.status());
        assertTrue(config.content().toString(CharsetUtil.UTF_8).contains("规则配置"));
        config.release();

        FullHttpResponse nodes = request(fixture.handler, get("/nodes"));
        assertEquals(HttpResponseStatus.OK, nodes.status());
        assertEquals("text/html; charset=UTF-8",
                nodes.headers().get(io.netty.handler.codec.http.HttpHeaderNames.CONTENT_TYPE));
        assertTrue(nodes.content().toString(CharsetUtil.UTF_8).length() > 0);
        nodes.release();
        fixture.executor.destroy();
    }

    @Test
    public void testNodesApiWithoutHandlerReturns405() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse get = request(fixture.handler, get("/api/nodes"));
        assertEquals(HttpResponseStatus.METHOD_NOT_ALLOWED, get.status());
        get.release();

        FullHttpResponse post = request(fixture.handler, post("/api/nodes/active", "{\"id\":\"x\"}", true));
        assertEquals(HttpResponseStatus.METHOD_NOT_ALLOWED, post.status());
        assertTrue(post.content().toString(CharsetUtil.UTF_8).contains("\"error\""));
        post.release();

        DefaultFullHttpRequest deleteNoHeader = new DefaultFullHttpRequest(
                HttpVersion.HTTP_1_1, HttpMethod.DELETE, "/api/nodes/n1");
        deleteNoHeader.headers().set("Host", "127.0.0.1:10810");
        FullHttpResponse rejected = request(fixture.handler, deleteNoHeader);
        assertEquals(HttpResponseStatus.FORBIDDEN, rejected.status());
        rejected.release();
        fixture.executor.destroy();
    }

    @Test
    public void testRulesReadAndWrite() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());

        FullHttpResponse saved = request(fixture.handler, post("/api/rules",
                "DOMAIN,example.com,PROXY" + System.lineSeparator(), true));
        assertEquals(HttpResponseStatus.OK, saved.status());
        saved.release();
        assertEquals(1, fixture.store.state().getRules().size());

        FullHttpResponse read = request(fixture.handler, get("/api/rules"));
        assertEquals(HttpResponseStatus.OK, read.status());
        assertTrue(read.content().toString(CharsetUtil.UTF_8).contains("DOMAIN,example.com,PROXY"));
        read.release();
        fixture.executor.destroy();
    }

    @Test
    public void testWriteRejectedWithoutCsrfHeader() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse response = request(fixture.handler, post("/api/rules",
                "DOMAIN,example.com,PROXY", false));
        assertEquals(HttpResponseStatus.FORBIDDEN, response.status());
        response.release();
        fixture.executor.destroy();
    }

    @Test
    public void testInvalidRulesReturnLineNumber() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse response = request(fixture.handler, post("/api/rules", "NOT-A-TYPE,x,PROXY", true));
        assertEquals(HttpResponseStatus.BAD_REQUEST, response.status());
        assertTrue(response.content().toString(CharsetUtil.UTF_8).contains("第 1 行"));
        response.release();
        fixture.executor.destroy();
    }

    @Test
    public void testSettingsRoundTrip() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse response = request(fixture.handler, post("/api/settings",
                "mode=global&final=direct&domainStrategy=as-is", true));
        assertEquals(HttpResponseStatus.OK, response.status());
        response.release();

        FullHttpResponse read = request(fixture.handler, get("/api/settings"));
        String json = read.content().toString(CharsetUtil.UTF_8);
        assertTrue(json.contains("\"mode\":\"global\""));
        assertTrue(json.contains("\"effectiveFinal\":\"proxy\""));
        read.release();
        fixture.executor.destroy();
    }

    @Test
    public void testGeoCodesApiReturnsCodeArrays() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse response = request(fixture.handler, get("/api/geo/codes"));
        assertEquals(HttpResponseStatus.OK, response.status());
        String json = response.content().toString(CharsetUtil.UTF_8);
        assertTrue(json.contains("\"geoip\":[]"));
        assertTrue(json.contains("\"geosite\":[]"));
        response.release();
        fixture.executor.destroy();
    }

    @Test
    public void testGeoSettingsRoundTrip() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FakeGeoAdmin geoAdmin = (FakeGeoAdmin) fixture.geoAdmin;

        FullHttpResponse initial = request(fixture.handler, get("/api/geo/settings"));
        assertEquals(HttpResponseStatus.OK, initial.status());
        String initialJson = initial.content().toString(CharsetUtil.UTF_8);
        assertTrue(initialJson.contains("\"mode\":\"direct\""));
        assertTrue(initialJson.contains("\"passwordSet\":false"));
        assertTrue(initialJson.contains("\"localProxyUrl\":\"http://127.0.0.1:10809\""));
        initial.release();

        FullHttpResponse saved = request(fixture.handler, post("/api/geo/settings",
                "mode=custom-http&proxyUrl=http%3A%2F%2F127.0.0.1%3A7890&proxyUsername=u&proxyPassword=p",
                true));
        assertEquals(HttpResponseStatus.OK, saved.status());
        saved.release();

        FullHttpResponse read = request(fixture.handler, get("/api/geo/settings"));
        String json = read.content().toString(CharsetUtil.UTF_8);
        assertTrue(json.contains("\"mode\":\"custom-http\""));
        assertTrue(json.contains("\"proxyUrl\":\"http://127.0.0.1:7890\""));
        assertTrue(json.contains("\"passwordSet\":true"));
        assertFalse("API 不能回显密码", json.contains("\"p\""));
        read.release();
        fixture.executor.destroy();
    }

    @Test
    public void testGeoSettingsInvalidModeRejected() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse response = request(fixture.handler,
                post("/api/geo/settings", "mode=socks5", true));
        assertEquals(HttpResponseStatus.BAD_REQUEST, response.status());
        response.release();
        fixture.executor.destroy();
    }

    @Test
    public void testGeoHistoryApi() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FakeGeoAdmin geoAdmin = (FakeGeoAdmin) fixture.geoAdmin;
        geoAdmin.history = Collections.singletonList(new GeoUpdateRecord(
                1000L, GeoUpdateRecord.TRIGGER_MANUAL, true, 25L, 10L, 20L, "direct", null));

        FullHttpResponse response = request(fixture.handler, get("/api/geo/history?limit=10"));
        assertEquals(HttpResponseStatus.OK, response.status());
        String json = response.content().toString(CharsetUtil.UTF_8);
        assertTrue(json.contains("\"trigger\":\"manual\""));
        assertTrue(json.contains("\"success\":true"));
        assertTrue(json.contains("\"geoipBytes\":10"));
        response.release();
        fixture.executor.destroy();
    }

    @Test
    public void testGeoScheduleApi() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse response = request(fixture.handler, get("/api/geo/schedule"));
        assertEquals(HttpResponseStatus.OK, response.status());
        String json = response.content().toString(CharsetUtil.UTF_8);
        assertTrue(json.contains("\"enabled\":true"));
        assertTrue(json.contains("\"cron\":\"0 0 3 * * ?\""));
        assertTrue(json.contains("\"timezone\":"));
        assertFalse("GET 不应在 worker 线程上计算运行列表", json.contains("\"nextRuns\""));
        response.release();
        fixture.executor.destroy();
    }

    @Test
    public void testGeoScheduleSaveAndPreview() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        String cron = java.net.URLEncoder.encode("0 0/30 * * * ?", "UTF-8");

        FullHttpResponse saved = request(fixture.handler,
                post("/api/geo/schedule", "enabled=1&cron=" + cron, true));
        assertEquals(HttpResponseStatus.OK, saved.status());
        saved.release();

        FullHttpResponse read = request(fixture.handler, get("/api/geo/schedule"));
        String json = read.content().toString(CharsetUtil.UTF_8);
        assertTrue(json.contains("\"cron\":\"0 0/30 * * * ?\""));
        read.release();

        FullHttpResponse preview = request(fixture.handler,
                getAdmin("/api/geo/schedule/preview?cron=" + cron + "&count=3"));
        assertEquals(HttpResponseStatus.OK, preview.status());
        String times = preview.content().toString(CharsetUtil.UTF_8);
        assertTrue(times.startsWith("["));
        assertEquals(3, times.split(",").length);
        preview.release();

        FullHttpResponse invalid = request(fixture.handler,
                getAdmin("/api/geo/schedule/preview?cron=" + java.net.URLEncoder.encode("bad cron", "UTF-8")));
        assertEquals(HttpResponseStatus.BAD_REQUEST, invalid.status());
        invalid.release();

        FullHttpResponse noHeader = request(fixture.handler,
                get("/api/geo/schedule/preview?cron=" + cron));
        assertEquals(HttpResponseStatus.FORBIDDEN, noHeader.status());
        noHeader.release();

        FullHttpResponse invalidSave = request(fixture.handler,
                post("/api/geo/schedule", "enabled=1&cron=bad", true));
        assertEquals(HttpResponseStatus.BAD_REQUEST, invalidSave.status());
        invalidSave.release();
        fixture.executor.destroy();
    }

    @Test
    public void testGeoSchedulePoisonCronRejected() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        for (String cron : new String[]{"0 0 3 * L ?", "0 0 3 31 2 ?", "0 0 3 * * ? 1970-1970"}) {
            String encoded = java.net.URLEncoder.encode(cron, "UTF-8");
            FullHttpResponse preview = request(fixture.handler,
                    getAdmin("/api/geo/schedule/preview?cron=" + encoded));
            assertEquals("预览应返回 400: " + cron, HttpResponseStatus.BAD_REQUEST, preview.status());
            assertTrue(preview.content().toString(CharsetUtil.UTF_8).length() > 0);
            preview.release();

            FullHttpResponse saved = request(fixture.handler,
                    post("/api/geo/schedule", "enabled=1&cron=" + encoded, true));
            assertEquals("保存应返回 400: " + cron, HttpResponseStatus.BAD_REQUEST, saved.status());
            saved.release();
        }
        fixture.executor.destroy();
    }

    @Test
    public void testStatusAndGeoUpdate() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse status = request(fixture.handler, get("/api/status"));
        assertEquals(HttpResponseStatus.OK, status.status());
        assertTrue(status.content().toString(CharsetUtil.UTF_8).contains("\"geoip\""));
        status.release();

        FullHttpResponse update = request(fixture.handler, post("/api/geo/update", "", true));
        assertEquals(HttpResponseStatus.ACCEPTED, update.status());
        update.release();
        fixture.executor.destroy();
    }

    @Test
    public void testNonGetOnReadApiReturns405() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse response = request(fixture.handler, post("/api/connections", "", true));
        assertEquals(HttpResponseStatus.METHOD_NOT_ALLOWED, response.status());
        response.release();
        fixture.executor.destroy();
    }

    @Test
    public void testGetWithDomainHostRejected() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse response = request(fixture.handler,
                withHost(get("/api/rules"), "attacker.example:10810"));
        assertEquals(HttpResponseStatus.FORBIDDEN, response.status());
        response.release();
        fixture.executor.destroy();
    }

    @Test
    public void testPostWithDomainHostRejected() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse response = request(fixture.handler,
                withHost(post("/api/rules", "DOMAIN,example.com,PROXY", true), "attacker.example:10810"));
        assertEquals(HttpResponseStatus.FORBIDDEN, response.status());
        response.release();
        assertEquals(0, fixture.store.state().getRules().size());
        fixture.executor.destroy();
    }

    @Test
    public void testMissingHostRejected() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpRequest request = get("/api/rules");
        request.headers().remove("Host");
        FullHttpResponse response = request(fixture.handler, request);
        assertEquals(HttpResponseStatus.FORBIDDEN, response.status());
        response.release();
        fixture.executor.destroy();
    }

    @Test
    public void testJvmSummaryApi() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse response = request(fixture.handler, get("/api/jvm/summary"));
        assertEquals(HttpResponseStatus.OK, response.status());
        String json = response.content().toString(CharsetUtil.UTF_8);
        assertTrue(json.contains("\"uptimeMillis\":"));
        assertTrue(json.contains("\"heap\":{\"used\":"));
        assertTrue(json.contains("\"timezone\":"));
        response.release();
        fixture.executor.destroy();
    }

    @Test
    public void testJvmSeriesApiFallsBackToDefaultWindow() throws Exception {
        Fixture fixture = new Fixture(tempFolder.getRoot());
        FullHttpResponse response = request(fixture.handler,
                get("/api/jvm/series?window=bad"));
        assertEquals(HttpResponseStatus.OK, response.status());
        String json = response.content().toString(CharsetUtil.UTF_8);
        assertTrue(json.contains("\"window\":\"15m\""));
        assertTrue(json.contains("\"points\":"));
        response.release();
        fixture.executor.destroy();
    }
}
