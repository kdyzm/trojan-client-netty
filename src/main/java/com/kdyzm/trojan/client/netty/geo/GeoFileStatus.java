package com.kdyzm.trojan.client.netty.geo;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class GeoFileStatus {
    private final String path;
    private final String url;
    private final boolean exists;
    private final long size;
    private final long downloadedAtMillis;
    private final String sha256;
}