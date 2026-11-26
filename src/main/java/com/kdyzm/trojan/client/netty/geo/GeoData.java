package com.kdyzm.trojan.client.netty.geo;

import lombok.extern.slf4j.Slf4j;

import java.net.InetAddress;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Slf4j
public final class GeoData {

    private static final GeoData EMPTY = new GeoData(Collections.emptyMap(), Collections.emptyMap());

    private final Map<String, List<GeoDomain>> sites;
    private final Map<String, GeoIpEntry> ips;
    private final ConcurrentMap<String, GeoSiteIndex> siteIndexes = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, GeoIpIndex> ipIndexes = new ConcurrentHashMap<>();

    public GeoData(Map<String, List<GeoDomain>> sites, Map<String, GeoIpEntry> ips) {
        this.sites = Collections.unmodifiableMap(new LinkedHashMap<>(sites));
        this.ips = Collections.unmodifiableMap(new LinkedHashMap<>(ips));
    }

    public static GeoData empty() {
        return EMPTY;
    }

    public boolean matchSite(String code, String host) {
        String key = code.toLowerCase();
        if (!sites.containsKey(key)) {
            return false;
        }
        GeoSiteIndex index = siteIndexes.get(key);
        if (index == null) {
            GeoSiteIndex built = new GeoSiteIndex(sites.get(key));
            GeoSiteIndex previous = siteIndexes.putIfAbsent(key, built);
            index = previous == null ? built : previous;
        }
        return index.matches(host);
    }

    public boolean matchIp(String code, InetAddress ip) {
        String key = code.toLowerCase();
        if (!ips.containsKey(key)) {
            return false;
        }
        GeoIpIndex index = ipIndexes.get(key);
        if (index == null) {
            GeoIpIndex built = new GeoIpIndex(ips.get(key));
            GeoIpIndex previous = ipIndexes.putIfAbsent(key, built);
            index = previous == null ? built : previous;
        }
        return index.matches(ip);
    }

    public Set<String> siteCodes() {
        return sites.keySet();
    }

    public Set<String> ipCodes() {
        return ips.keySet();
    }

    public void prepare(Set<String> siteCodes, Set<String> ipCodes) {
        for (String code : siteCodes) {
            String key = code.toLowerCase();
            if (sites.containsKey(key) && !siteIndexes.containsKey(key)) {
                siteIndexes.put(key, new GeoSiteIndex(sites.get(key)));
            }
        }
        for (String code : ipCodes) {
            String key = code.toLowerCase();
            if (ips.containsKey(key) && !ipIndexes.containsKey(key)) {
                ipIndexes.put(key, new GeoIpIndex(ips.get(key)));
            }
        }
    }
}
