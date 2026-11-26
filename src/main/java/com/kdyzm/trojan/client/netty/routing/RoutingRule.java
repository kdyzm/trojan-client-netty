package com.kdyzm.trojan.client.netty.routing;

import lombok.Getter;

import java.util.Locale;

@Getter
public final class RoutingRule {

    private final RuleType type;
    private final String value;
    private final RoutingDecision action;

    public RoutingRule(RuleType type, String value, RoutingDecision action) {
        if (type == null) {
            throw new IllegalArgumentException("规则类型不能为空");
        }
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("规则值不能为空");
        }
        if (action == null) {
            throw new IllegalArgumentException("规则动作不能为空");
        }
        String normalized = normalizeValue(type, value.trim());
        if (normalized.isEmpty()) {
            //如 DOMAIN-SUFFIX,.,PROXY 归一化后为空，必须在写入前拒绝，否则会生成启动即失败的规则文件
            throw new IllegalArgumentException("规则值不能为空");
        }
        this.type = type;
        this.value = normalized;
        this.action = action;
    }

    private static String normalizeValue(RuleType type, String value) {
        if (type == RuleType.DOMAIN || type == RuleType.DOMAIN_SUFFIX) {
            // 域名与域名后缀需与 DomainMatcher.normalize 的 host 归一化保持一致：去首尾点
            return stripDots(value.toLowerCase(Locale.ROOT));
        }
        if (type == RuleType.DOMAIN_KEYWORD || type == RuleType.GEOIP
                || type == RuleType.GEOSITE) {
            return value.toLowerCase(Locale.ROOT);
        }
        return value;
    }

    private static String stripDots(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && value.charAt(start) == '.') {
            start++;
        }
        while (end > start && value.charAt(end - 1) == '.') {
            end--;
        }
        return value.substring(start, end);
    }

    public String toLine() {
        return type.wireName() + "," + value + "," + action.name();
    }
}
