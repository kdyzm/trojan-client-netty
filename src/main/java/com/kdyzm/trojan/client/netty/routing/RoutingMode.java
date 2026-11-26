package com.kdyzm.trojan.client.netty.routing;

import java.util.Locale;

public enum RoutingMode {
    RULE,
    GLOBAL,
    DIRECT;

    public static RoutingMode from(String raw) {
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if ("PAC".equals(value)) {
            return RULE;
        }
        return valueOf(value);
    }

    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
