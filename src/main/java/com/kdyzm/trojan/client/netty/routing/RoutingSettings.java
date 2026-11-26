package com.kdyzm.trojan.client.netty.routing;

import lombok.Getter;

import java.util.Locale;

@Getter
public final class RoutingSettings {

    private final RoutingMode mode;
    private final RoutingDecision finalDecision;
    private final DomainStrategy domainStrategy;

    public RoutingSettings(RoutingMode mode, RoutingDecision finalDecision, DomainStrategy domainStrategy) {
        if (mode == null || finalDecision == null || domainStrategy == null) {
            throw new IllegalArgumentException("路由设置不能为空");
        }
        if (finalDecision == RoutingDecision.BLOCK) {
            throw new IllegalArgumentException("final 只能是 proxy 或 direct");
        }
        this.mode = mode;
        this.finalDecision = finalDecision;
        this.domainStrategy = domainStrategy;
    }

    public static RoutingSettings defaults() {
        return new RoutingSettings(RoutingMode.RULE, RoutingDecision.DIRECT, DomainStrategy.AS_IS);
    }

    public static RoutingSettings parse(String mode, String finalValue, String strategy, RoutingSettings fallback) {
        RoutingMode parsedMode = isBlank(mode) ? fallback.getMode() : RoutingMode.from(mode);
        RoutingDecision parsedFinal = isBlank(finalValue) ? fallback.getFinalDecision() : parseFinal(finalValue);
        DomainStrategy parsedStrategy = isBlank(strategy) ? fallback.getDomainStrategy() : DomainStrategy.from(strategy);
        return new RoutingSettings(parsedMode, parsedFinal, parsedStrategy);
    }

    private static RoutingDecision parseFinal(String value) {
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if ("DIRECT".equals(normalized)) {
            return RoutingDecision.DIRECT;
        }
        if ("PROXY".equals(normalized)) {
            return RoutingDecision.PROXY;
        }
        throw new IllegalArgumentException("final 只能是 proxy 或 direct: " + value);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
