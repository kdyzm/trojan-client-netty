package com.kdyzm.trojan.client.netty.routing;

import java.util.Locale;

public enum DomainStrategy {
    AS_IS,
    IP_IF_NON_MATCH;

    public static DomainStrategy from(String raw) {
        return valueOf(raw.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
    }

    public String wireName() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
