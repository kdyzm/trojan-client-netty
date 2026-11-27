package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class HttpGeoDownloaderTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testDownloadFollowsHttpServer() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/data", exchange -> {
            byte[] body = new byte[]{1, 2, 3, 4};
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            HttpGeoDownloader downloader = new HttpGeoDownloader(2000, 2000);
            byte[] data = downloader.download("http://127.0.0.1:" + port + "/data", 1024);
            assertEquals(4, data.length);
        } finally {
            server.stop(0);
        }
    }

    @Test(expected = IOException.class)
    public void testOversizeRejected() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/big", exchange -> {
            byte[] body = new byte[2048];
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            HttpGeoDownloader downloader = new HttpGeoDownloader(2000, 2000);
            downloader.download("http://127.0.0.1:" + port + "/big", 1024);
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testCustomHttpProxyWithBasicAuth() throws Exception {
        AtomicReference<String> proxyAuth = new AtomicReference<>();
        HttpServer proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxy.createContext("/", exchange -> {
            proxyAuth.set(exchange.getRequestHeaders().getFirst("Proxy-Authorization"));
            byte[] body = new byte[]{7, 8, 9};
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        proxy.start();
        try {
            int proxyPort = proxy.getAddress().getPort();
            Path settingsFile = tempFolder.newFile("geo-settings.yml").toPath();
            GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(settingsFile);
            store.save(new GeoDownloadSettings(GeoDownloadSettings.Mode.CUSTOM_HTTP,
                    "http://127.0.0.1:" + proxyPort, "alice", "secret"));
            ConfigProperties properties = new ConfigProperties();
            properties.setHttpPort(0);
            HttpGeoDownloader downloader = new HttpGeoDownloader(2000, 2000, properties, store);

            byte[] data = downloader.download("http://geo.example.test/data", 1024);
            assertArrayEquals(new byte[]{7, 8, 9}, data);
            String expected = "Basic " + Base64.getEncoder().encodeToString(
                    "alice:secret".getBytes(StandardCharsets.UTF_8));
            assertEquals(expected, proxyAuth.get());
        } finally {
            proxy.stop(0);
        }
    }

    @Test
    public void testHttpsProxySendsBasicAuthOnConnect() throws Exception {
        AtomicReference<String> proxyAuth = new AtomicReference<>();
        CountDownLatch handled = new CountDownLatch(1);
        ServerSocket proxy = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        proxy.setSoTimeout(5000);
        Thread proxyThread = new Thread(() -> {
            try {
                while (proxyAuth.get() == null) {
                    try (Socket socket = proxy.accept()) {
                        socket.setSoTimeout(2500);
                        BufferedReader reader = new BufferedReader(
                                new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                        OutputStream out = socket.getOutputStream();
                        String requestLine;
                        while ((requestLine = reader.readLine()) != null) {
                            String auth = null;
                            String line;
                            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                                String prefix = "Proxy-Authorization:";
                                if (line.regionMatches(true, 0, prefix, 0, prefix.length())) {
                                    auth = line.substring(prefix.length()).trim();
                                }
                            }
                            if (requestLine.isEmpty()) {
                                continue;
                            }
                            if (auth != null) {
                                proxyAuth.set(auth);
                                writeProxyResponse(out, "502 Bad Gateway", false);
                                return;
                            }
                            writeProxyResponse(out, "407 Proxy Authentication Required", true);
                        }
                    } catch (SocketTimeoutException ignored) {
                        // JDK 可能换新连接重试，继续 accept
                    }
                }
            } catch (Exception ignored) {
                // 认证头缺失时由断言报告
            } finally {
                handled.countDown();
            }
        }, "geo-proxy-test");
        proxyThread.setDaemon(true);
        proxyThread.start();

        try {
            int proxyPort = proxy.getLocalPort();
            Path settingsFile = tempFolder.newFile("geo-settings-https.yml").toPath();
            GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(settingsFile);
            store.save(new GeoDownloadSettings(GeoDownloadSettings.Mode.CUSTOM_HTTP,
                    "http://127.0.0.1:" + proxyPort, "alice", "secret"));
            ConfigProperties properties = new ConfigProperties();
            properties.setHttpPort(0);
            HttpGeoDownloader downloader = new HttpGeoDownloader(2000, 2000, properties, store);

            try {
                downloader.download("https://geo.example.test/geoip.dat", 1024);
                fail("代理返回 502 时应抛出 IOException");
            } catch (IOException expected) {
                // 502 之后不再需要真实 TLS 目标
            }
        } finally {
            proxy.close();
            proxyThread.join(3000);
        }

        assertTrue("代理线程未结束", handled.await(1, TimeUnit.SECONDS));
        String expected = "Basic " + Base64.getEncoder().encodeToString(
                "alice:secret".getBytes(StandardCharsets.UTF_8));
        assertEquals("HTTPS CONNECT 必须携带代理认证", expected, proxyAuth.get());
    }

    private static void writeProxyResponse(OutputStream out, String status, boolean authenticate) throws IOException {
        StringBuilder response = new StringBuilder("HTTP/1.1 ").append(status).append("\r\n");
        if (authenticate) {
            response.append("Proxy-Authenticate: Basic realm=\"geo\"\r\n");
        }
        response.append("Content-Length: 0\r\n\r\n");
        out.write(response.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    @Test
    public void testLocalModeUsesConfiguredHttpPort() throws Exception {
        AtomicReference<String> requested = new AtomicReference<>();
        HttpServer proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxy.createContext("/", exchange -> {
            requested.set(exchange.getRequestURI().toString());
            byte[] body = new byte[]{1};
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        proxy.start();
        try {
            Path settingsFile = tempFolder.newFile("geo-settings-local.yml").toPath();
            GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(settingsFile);
            store.save(new GeoDownloadSettings(GeoDownloadSettings.Mode.LOCAL_HTTP, "", "", ""));
            ConfigProperties properties = new ConfigProperties();
            properties.setHttpPort(proxy.getAddress().getPort());
            HttpGeoDownloader downloader = new HttpGeoDownloader(2000, 2000, properties, store);

            byte[] data = downloader.download("http://geo.example.test/local", 1024);
            assertArrayEquals(new byte[]{1}, data);
            assertEquals("http://geo.example.test/local", requested.get());
        } finally {
            proxy.stop(0);
        }
    }
}