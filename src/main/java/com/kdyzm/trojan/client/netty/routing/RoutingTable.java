package com.kdyzm.trojan.client.netty.routing;

import com.kdyzm.trojan.client.netty.geo.GeoData;
import lombok.Getter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Getter
public final class RoutingTable {

    private final List<CompiledRule> rules;
    private final RoutingSettings settings;
    private final GeoData geoData;

    public RoutingTable(List<CompiledRule> rules, RoutingSettings settings, GeoData geoData) {
        this.rules = Collections.unmodifiableList(new ArrayList<>(rules));
        this.settings = settings;
        this.geoData = geoData;
    }

    public static RoutingTable empty() {
        return new RoutingTable(Collections.<CompiledRule>emptyList(), RoutingSettings.defaults(), GeoData.empty());
    }

    public Set<String> referencedGeoSiteCodes() {
        Set<String> codes = new LinkedHashSet<>();
        for (CompiledRule rule : rules) {
            if (rule.getType() == RuleType.GEOSITE) {
                codes.add(rule.getValue());
            }
        }
        return codes;
    }

    public Set<String> referencedGeoIpCodes() {
        Set<String> codes = new LinkedHashSet<>();
        for (CompiledRule rule : rules) {
            if (rule.getType() == RuleType.GEOIP) {
                codes.add(rule.getValue());
            }
        }
        return codes;
    }
}
