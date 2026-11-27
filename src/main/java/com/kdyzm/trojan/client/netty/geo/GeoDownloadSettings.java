package com.kdyzm.trojan.client.netty.geo;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Geo 数据下载代理设置：直连 / 本地 HTTP 代理 / 自定义 HTTP 代理。
 */
public final class GeoDownloadSettings {

    public enum Mode {
        DIRECT("direct"),
        LOCAL_HTTP("local-http"),
        CUSTOM_HTTP("custom-http");

        private final String wireName;

        Mode(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }

        public static Mode parse(String value) {
            if (value == null) {
                throw new IllegalArgumentException("下载方式不能为空");
            }
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            for (Mode mode : values()) {
                if (mode.wireName.equals(normalized)) {
                    return mode;
                }
            }
            throw new IllegalArgumentException("未知的下载方式: " + value);
        }
    }

    private final Mode mode;
    private final String proxyUrl;
    private final String proxyUsername;
    private final String proxyPassword;

    public GeoDownloadSettings(Mode mode, String proxyUrl, String proxyUsername, String proxyPassword) {
        if (mode == null) {
            throw new IllegalArgumentException("下载方式不能为空");
        }
        this.mode = mode;
        this.proxyUrl = normalize(mode, proxyUrl);
        this.proxyUsername = mode == Mode.DIRECT ? "" : (proxyUsername == null ? "" : proxyUsername.trim());
        this.proxyPassword = mode == Mode.DIRECT ? "" : (proxyPassword == null ? "" : proxyPassword);
        validate();
    }

    public static GeoDownloadSettings direct() {
        return new GeoDownloadSettings(Mode.DIRECT, "", "", "");
    }

    private static String normalize(Mode mode, String proxyUrl) {
        if (mode != Mode.CUSTOM_HTTP || proxyUrl == null) {
            return "";
        }
        return proxyUrl.trim();
    }

    private void validate() {
        if (mode == Mode.CUSTOM_HTTP) {
            URI parsed;
            try {
                parsed = new URI(proxyUrl);
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException("代理地址格式非法: " + proxyUrl);
            }
            if (!"http".equalsIgnoreCase(parsed.getScheme()) || parsed.getHost() == null
                    || parsed.getHost().isEmpty()) {
                throw new IllegalArgumentException("代理地址必须是 http://host:port");
            }
            int port = parsed.getPort();
            if (port != -1 && (port <= 0 || port > 65535)) {
                throw new IllegalArgumentException("代理端口必须在 1-65535 之间: " + port);
            }
            if (parsed.getPath() != null && !parsed.getPath().isEmpty() && !"/".equals(parsed.getPath())) {
                throw new IllegalArgumentException("代理地址不能包含路径: " + proxyUrl);
            }
            if (parsed.getUserInfo() != null) {
                throw new IllegalArgumentException("请在用户名/密码字段填写代理认证信息");
            }
        }
        if (!proxyPassword.isEmpty() && proxyUsername.isEmpty()) {
            throw new IllegalArgumentException("填写代理密码时必须同时填写用户名");
        }
    }

    /** 实际代理地址；本地模式返回 127.0.0.1:<httpPort> */
    public URI proxyUri(int localHttpPort) {
        if (mode == Mode.LOCAL_HTTP) {
            try {
                return new URI("http://127.0.0.1:" + localHttpPort);
            } catch (URISyntaxException e) {
                throw new IllegalStateException(e);
            }
        }
        if (mode == Mode.CUSTOM_HTTP) {
            try {
                return new URI(proxyUrl);
            } catch (URISyntaxException e) {
                throw new IllegalStateException(e);
            }
        }
        return null;
    }

    public boolean requiresProxy() {
        return mode != Mode.DIRECT;
    }

    public boolean hasCredentials() {
        return !proxyUsername.isEmpty();
    }

    public Mode getMode() {
        return mode;
    }

    public String getProxyUrl() {
        return proxyUrl;
    }

    public String getProxyUsername() {
        return proxyUsername;
    }

    public String getProxyPassword() {
        return proxyPassword;
    }

    public boolean isPasswordSet() {
        return !proxyPassword.isEmpty();
    }
}
