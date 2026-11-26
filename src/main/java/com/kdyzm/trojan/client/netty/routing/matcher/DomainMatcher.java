package com.kdyzm.trojan.client.netty.routing.matcher;

import java.util.Locale;

public final class DomainMatcher {

    private DomainMatcher() {
    }

    public static String normalize(String host) {
        if (host == null) {
            return "";
        }
        String result = host.trim().toLowerCase(Locale.ROOT);
        int start = 0;
        int end = result.length();
        while (start < end && result.charAt(start) == '.') {
            start++;
        }
        while (end > start && result.charAt(end - 1) == '.') {
            end--;
        }
        return result.substring(start, end);
    }

    public static boolean exact(String host, String value) {
        return normalize(host).equals(value);
    }

    public static boolean suffix(String host, String suffix) {
        String h = normalize(host);
        return h.equals(suffix) || h.endsWith("." + suffix);
    }

    public static boolean keyword(String host, String keyword) {
        return normalize(host).contains(keyword);
    }
}
