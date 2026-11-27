package com.kdyzm.trojan.client.netty.geo;

import java.io.IOException;

public interface GeoDownloader {

    byte[] download(String url, int maxBytes) throws IOException;

    /**
     * 使用本次更新开始时快照的下载设置；实现不支持时回退到两参方法。
     */
    default byte[] download(String url, int maxBytes, GeoDownloadSettings settings) throws IOException {
        return download(url, maxBytes);
    }
}