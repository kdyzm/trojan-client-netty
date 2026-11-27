package com.kdyzm.trojan.client.netty.geo;

import java.io.IOException;
import java.util.List;

public interface GeoAdmin {

    GeoStatus status();

    boolean updateNow();

    GeoDownloadSettings downloadSettings();

    void saveDownloadSettings(String mode, String proxyUrl, String username,
                              String password, boolean clearPassword) throws IOException;

    List<GeoUpdateRecord> updateHistory(int limit);

    /**
     * 本机 HTTP 代理地址，供页面展示“本地 HTTP 代理”模式实际使用的地址；无法确定时返回 null。
     */
    default String localProxyUrl() {
        return null;
    }
}
