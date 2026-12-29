package com.kdyzm.trojan.client.netty.proxy;

import com.kdyzm.trojan.client.netty.geo.GeoDownloader;
import com.kdyzm.trojan.client.netty.geo.GeoDownloadSettingsStore;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;

/**
 * 订阅拉取实现：复用 Geo 下载器的代理设置（本地 HTTP / 自定义 HTTP / 直连）与连接/读取超时，
 * 限制最大响应大小为 5 MB，并按 UTF-8 解码为文本。
 * 订阅 URL 可能包含 token，日志与异常消息不得输出 URL 原文。
 */
public final class HttpSubscriptionFetcher implements SubscriptionFetcher {

    /**
     * 订阅响应体最大字节数（5 MB）
     */
    public static final int MAX_BYTES = 5 * 1024 * 1024;

    private static final String INVALID_URL_MESSAGE = "订阅链接格式无效";

    private final GeoDownloader downloader;

    private final GeoDownloadSettingsStore settingsStore;

    public HttpSubscriptionFetcher(GeoDownloader downloader, GeoDownloadSettingsStore settingsStore) {
        if (downloader == null) {
            throw new IllegalArgumentException("下载器不能为空");
        }
        if (settingsStore == null) {
            throw new IllegalArgumentException("Geo 下载设置存储不能为空");
        }
        this.downloader = downloader;
        this.settingsStore = settingsStore;
    }

    @Override
    public String fetch(String url) throws IOException {
        String normalizedUrl = validateUrl(url);
        byte[] data;
        try {
            data = downloader.download(normalizedUrl, MAX_BYTES, settingsStore.current());
        } catch (MalformedURLException e) {
            //异常消息可能回显含 token 的完整 URL，统一替换为脱敏提示
            throw new IOException(INVALID_URL_MESSAGE);
        } catch (ClassCastException e) {
            //非 HTTP(S) 连接实现强制转换 HttpURLConnection 失败，同样不回显原始 URL
            throw new IOException(INVALID_URL_MESSAGE);
        }
        if (data == null || data.length == 0) {
            throw new IOException("订阅内容为空");
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    /**
     * 校验并规范化 URL：仅允许 http/https，必须包含主机/授权部分；错误消息不回显 URL。
     */
    private static String validateUrl(String url) {
        if (url == null) {
            throw new IllegalArgumentException("订阅链接不能为空");
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("订阅链接不能为空");
        }
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(INVALID_URL_MESSAGE);
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException(INVALID_URL_MESSAGE);
        }
        String host = uri.getHost();
        String authority = uri.getRawAuthority();
        boolean hostPresent = host != null && !host.trim().isEmpty();
        boolean authorityPresent = authority != null && !authority.trim().isEmpty()
                && !authority.trim().endsWith("@");
        if (!hostPresent && !authorityPresent) {
            throw new IllegalArgumentException(INVALID_URL_MESSAGE);
        }
        return trimmed;
    }
}
