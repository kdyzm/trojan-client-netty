package com.kdyzm.trojan.client.netty.routing.matcher;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class SuffixSet {

    private final Set<String> suffixes;

    private SuffixSet(Set<String> suffixes) {
        this.suffixes = suffixes;
    }

    public static SuffixSet of(Collection<String> items) {
        Set<String> set = new HashSet<>();
        for (String item : items) {
            set.add(DomainMatcher.normalize(item));
        }
        return new SuffixSet(Collections.unmodifiableSet(set));
    }

    public boolean containsSuffix(String host) {
        String h = DomainMatcher.normalize(host);
        while (!h.isEmpty()) {
            if (suffixes.contains(h)) {
                return true;
            }
            int dot = h.indexOf('.');
            if (dot < 0) {
                break;
            }
            h = h.substring(dot + 1);
        }
        return false;
    }
}
