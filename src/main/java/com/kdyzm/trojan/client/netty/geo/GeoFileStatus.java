package com.kdyzm.trojan.client.netty.geo;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class GeoFileStatus {
    /** 配置中的路径（可能是相对数据目录的写法） */
    private final String path;
    /** 解析后的磁盘绝对路径，便于用户定位实际文件 */
    private final String absolutePath;
    private final String url;
    private final boolean exists;
    private final long size;
    private final long downloadedAtMillis;
    private final String sha256;
}