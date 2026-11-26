package com.kdyzm.trojan.client.netty.geo;

public enum GeoDomainType {
    PLAIN,
    REGEX,
    DOMAIN,
    FULL;

    public static GeoDomainType fromInt(int value) {
        if (value < 0 || value >= values().length) {
            throw new IllegalArgumentException("未知 Geo 域名类型: " + value);
        }
        return values()[value];
    }
}
