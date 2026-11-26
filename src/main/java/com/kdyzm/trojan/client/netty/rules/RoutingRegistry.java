package com.kdyzm.trojan.client.netty.rules;

import com.kdyzm.trojan.client.netty.geo.GeoData;
import com.kdyzm.trojan.client.netty.routing.CompiledRule;
import com.kdyzm.trojan.client.netty.routing.RoutingRule;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.routing.RoutingTable;
import com.kdyzm.trojan.client.netty.routing.RuleCompiler;

import java.util.List;

public class RoutingRegistry {

    private volatile RoutingTable table = RoutingTable.empty();

    public RoutingTable current() {
        return table;
    }

    public synchronized void rebuildRules(List<RoutingRule> rules, RoutingSettings settings) {
        List<CompiledRule> compiled = RuleCompiler.compile(rules);
        RoutingTable old = table;
        GeoData geoData = old.getGeoData();
        RoutingTable fresh = new RoutingTable(compiled, settings, geoData);
        geoData.prepare(fresh.referencedGeoSiteCodes(), fresh.referencedGeoIpCodes());
        table = fresh;
    }

    public synchronized void rebuildGeo(GeoData geoData) {
        RoutingTable old = table;
        geoData.prepare(old.referencedGeoSiteCodes(), old.referencedGeoIpCodes());
        table = new RoutingTable(old.getRules(), old.getSettings(), geoData);
    }
}
