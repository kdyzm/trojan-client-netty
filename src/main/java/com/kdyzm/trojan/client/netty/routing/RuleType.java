package com.kdyzm.trojan.client.netty.routing;

import java.util.Locale;

public enum RuleType {
    DOMAIN(true, false),
    DOMAIN_SUFFIX(true, false),
    DOMAIN_KEYWORD(true, false),
    DOMAIN_REGEX(true, false),
    IP_CIDR(false, true),
    IP_CIDR6(false, true),
    GEOIP(false, true),
    GEOSITE(true, false);

    private final boolean domainType;
    private final boolean ipType;

    RuleType(boolean domainType, boolean ipType) {
        this.domainType = domainType;
        this.ipType = ipType;
    }

    public boolean isDomainType() {
        return domainType;
    }

    public boolean isIpType() {
        return ipType;
    }

    public String wireName() {
        return name().replace('_', '-');
    }

    public static RuleType from(String raw) {
        return valueOf(raw.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
    }
}
