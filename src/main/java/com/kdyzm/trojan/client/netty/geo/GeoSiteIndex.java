package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.routing.matcher.DomainMatcher;
import com.kdyzm.trojan.client.netty.routing.matcher.SuffixSet;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

public final class GeoSiteIndex {

    private final Set<String> exact = new HashSet<>();
    private final List<String> suffixes = new ArrayList<>();
    private final List<String> keywords = new ArrayList<>();
    private final List<Pattern> patterns = new ArrayList<>();
    private SuffixSet suffixSet;

    public GeoSiteIndex(List<GeoDomain> domains) {
        for (GeoDomain domain : domains) {
            switch (domain.getType()) {
                case FULL:
                    exact.add(DomainMatcher.normalize(domain.getValue()));
                    break;
                case DOMAIN:
                    suffixes.add(DomainMatcher.normalize(domain.getValue()));
                    break;
                case PLAIN:
                    keywords.add(domain.getValue().toLowerCase());
                    break;
                case REGEX:
                    patterns.add(Pattern.compile(domain.getValue(), Pattern.CASE_INSENSITIVE));
                    break;
                default:
                    break;
            }
        }
        this.suffixSet = SuffixSet.of(suffixes);
    }

    public boolean matches(String host) {
        String h = DomainMatcher.normalize(host);
        if (exact.contains(h)) {
            return true;
        }
        if (suffixSet.containsSuffix(h)) {
            return true;
        }
        for (String keyword : keywords) {
            if (h.contains(keyword)) {
                return true;
            }
        }
        for (Pattern pattern : patterns) {
            if (pattern.matcher(h).matches()) {
                return true;
            }
        }
        return false;
    }
}
