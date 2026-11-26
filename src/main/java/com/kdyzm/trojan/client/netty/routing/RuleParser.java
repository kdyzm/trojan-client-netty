package com.kdyzm.trojan.client.netty.routing;

import com.kdyzm.trojan.client.netty.routing.matcher.CidrBlock;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public final class RuleParser {

    private RuleParser() {
    }

    public static List<RoutingRule> parseAll(String text) {
        List<String> lines = readLines(text);
        List<RoutingRule> rules = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            try {
                rules.add(parse(line));
            } catch (IllegalArgumentException e) {
                throw new RuleParseException(i + 1, e.getMessage());
            }
        }
        return rules;
    }

    public static RoutingRule parse(String line) {
        if (line == null) {
            throw new IllegalArgumentException("规则不能为空");
        }
        String trimmed = line.trim();
        int first = trimmed.indexOf(',');
        int last = trimmed.lastIndexOf(',');
        if (first <= 0 || last <= first) {
            throw new IllegalArgumentException("规则格式应为 TYPE,VALUE,ACTION");
        }
        String typeText = trimmed.substring(0, first).trim();
        String value = trimmed.substring(first + 1, last).trim();
        String actionText = trimmed.substring(last + 1).trim();

        RuleType type;
        try {
            type = RuleType.from(typeText);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知规则类型: " + typeText);
        }
        RoutingDecision action;
        try {
            action = RoutingDecision.valueOf(actionText.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知规则动作: " + actionText);
        }
        if (value.isEmpty()) {
            throw new IllegalArgumentException("规则值不能为空");
        }
        validateValue(type, value);
        return new RoutingRule(type, value, action);
    }

    private static void validateValue(RuleType type, String value) {
        if (type == RuleType.DOMAIN_REGEX) {
            try {
                Pattern.compile(value, Pattern.CASE_INSENSITIVE);
            } catch (PatternSyntaxException e) {
                throw new IllegalArgumentException("非法正则: " + e.getDescription());
            }
        } else if (type == RuleType.IP_CIDR || type == RuleType.IP_CIDR6) {
            CidrBlock block;
            try {
                block = CidrBlock.parse(value);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("非法 CIDR: " + value);
            }
            boolean ipv4 = block.bitLength() == 32;
            if (type == RuleType.IP_CIDR && !ipv4) {
                throw new IllegalArgumentException("IP-CIDR 只接受 IPv4");
            }
            if (type == RuleType.IP_CIDR6 && ipv4) {
                throw new IllegalArgumentException("IP-CIDR6 只接受 IPv6");
            }
        } else if (type == RuleType.GEOIP || type == RuleType.GEOSITE) {
            if (!isGeoCode(value)) {
                throw new IllegalArgumentException(type.wireName() + " 的 code 只能包含字母、数字、-、!、_");
            }
        }
    }

    private static boolean isGeoCode(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '!' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return !value.isEmpty();
    }

    private static List<String> readLines(String text) {
        List<String> lines = new ArrayList<>();
        if (text == null) {
            return lines;
        }
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        } catch (IOException e) {
            throw new IllegalStateException("读取规则文本失败", e);
        }
        return lines;
    }
}
