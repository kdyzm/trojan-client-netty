package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.properties.ConfigProperties;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Authenticator;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.util.Base64;

public class HttpGeoDownloader implements GeoDownloader {

    private static final Object AUTHENTICATOR_LOCK = new Object();
    private static final String TUNNELING_AUTH_PROPERTY = "jdk.http.auth.tunneling.disabledSchemes";

    static {
        enableTunnelingBasicAuth();
    }

    /**
     * JDK 8u111 起默认禁用 CONNECT 隧道的 Basic 认证（jdk.http.auth.tunneling.disabledSchemes=Basic）。
     * Geo 默认源是 https 地址，走带认证的 HTTP 代理时必须显式放开；用户已设置该属性时尊重用户配置。
     */
    public static void enableTunnelingBasicAuth() {
        if (System.getProperty(TUNNELING_AUTH_PROPERTY) == null) {
            System.setProperty(TUNNELING_AUTH_PROPERTY, "");
        }
    }

    private final int connectTimeoutMillis;
    private final int readTimeoutMillis;
    private final ConfigProperties configProperties;
    private final GeoDownloadSettingsStore settingsStore;

    /** 单元测试/直连场景 */
    public HttpGeoDownloader(int connectTimeoutMillis, int readTimeoutMillis) {
        this(connectTimeoutMillis, readTimeoutMillis, null, null);
    }

    public HttpGeoDownloader(int connectTimeoutMillis, int readTimeoutMillis,
                             ConfigProperties configProperties, GeoDownloadSettingsStore settingsStore) {
        this.connectTimeoutMillis = connectTimeoutMillis;
        this.readTimeoutMillis = readTimeoutMillis;
        this.configProperties = configProperties;
        this.settingsStore = settingsStore;
    }

    @Override
    public byte[] download(String url, int maxBytes) throws IOException {
        GeoDownloadSettings settings = settingsStore == null
                ? GeoDownloadSettings.direct() : settingsStore.current();
        return download(url, maxBytes, settings);
    }

    @Override
    public byte[] download(String url, int maxBytes, GeoDownloadSettings settings) throws IOException {
        if (settings == null) {
            settings = GeoDownloadSettings.direct();
        }
        Proxy proxy = resolveProxy(settings);
        HttpURLConnection connection = (HttpURLConnection) (proxy == null
                ? new URL(url).openConnection() : new URL(url).openConnection(proxy));
        connection.setInstanceFollowRedirects(true);
        connection.setConnectTimeout(connectTimeoutMillis);
        connection.setReadTimeout(readTimeoutMillis);
        connection.setRequestProperty("User-Agent", "trojan-client-netty");

        boolean authChanged = false;
        if (proxy != null && settings.hasCredentials()) {
            String token = Base64.getEncoder().encodeToString(
                    (settings.getProxyUsername() + ":" + settings.getProxyPassword())
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            connection.setRequestProperty("Proxy-Authorization", "Basic " + token);
            synchronized (AUTHENTICATOR_LOCK) {
                //JDK 8 没有 Authenticator.getDefault()，工程内没有其他 Authenticator，用完恢复为 null
                Authenticator.setDefault(new ProxyAuthenticator(
                        settings.getProxyUsername(), settings.getProxyPassword()));
                authChanged = true;
            }
        }
        try {
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new IOException("下载失败，HTTP 状态码: " + status);
            }
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    if (out.size() > maxBytes) {
                        throw new IOException("下载内容超过上限: " + maxBytes);
                    }
                }
                if (out.size() == 0) {
                    throw new IOException("下载内容为空");
                }
                return out.toByteArray();
            }
        } finally {
            if (authChanged) {
                synchronized (AUTHENTICATOR_LOCK) {
                    Authenticator.setDefault(null);
                }
            }
            connection.disconnect();
        }
    }

    private Proxy resolveProxy(GeoDownloadSettings settings) {
        if (!settings.requiresProxy()) {
            return null;
        }
        if (configProperties == null) {
            throw new IllegalStateException("未注入 ConfigProperties，无法使用代理下载");
        }
        Integer httpPort = configProperties.getHttpPort();
        if (settings.getMode() == GeoDownloadSettings.Mode.LOCAL_HTTP
                && (httpPort == null || httpPort <= 0)) {
            throw new IllegalStateException("未配置本机 HTTP 代理端口");
        }
        URI uri = settings.proxyUri(httpPort == null ? 0 : httpPort);
        int port = uri.getPort();
        if (port == -1) {
            port = 80;
        } else if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException("代理端口必须在 1-65535 之间: " + port);
        }
        return new Proxy(Proxy.Type.HTTP, new InetSocketAddress(uri.getHost(), port));
    }

    private static final class ProxyAuthenticator extends Authenticator {
        private final String username;
        private final String password;

        private ProxyAuthenticator(String username, String password) {
            this.username = username;
            this.password = password;
        }

        @Override
        protected PasswordAuthentication getPasswordAuthentication() {
            if (getRequestorType() == RequestorType.PROXY) {
                return new PasswordAuthentication(username, password.toCharArray());
            }
            return null;
        }
    }
}
