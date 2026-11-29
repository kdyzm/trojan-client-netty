package com.kdyzm.trojan.client.netty.web;

import com.kdyzm.trojan.client.netty.geo.GeoData;
import com.kdyzm.trojan.client.netty.geo.GeoDomain;
import com.kdyzm.trojan.client.netty.geo.GeoDomainType;
import com.kdyzm.trojan.client.netty.geo.GeoFileStatus;
import com.kdyzm.trojan.client.netty.geo.GeoIpEntry;
import com.kdyzm.trojan.client.netty.geo.GeoStatus;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.routing.RoutingTable;
import com.kdyzm.trojan.client.netty.routing.matcher.CidrBlock;
import com.kdyzm.trojan.client.netty.rules.RulesState;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class AdminJsonWriterTest {

    @Test
    public void testSettingsJson() {
        RoutingTable table = new RoutingTable(Collections.emptyList(),
                RoutingSettings.parse("global", "direct", "as-is", RoutingSettings.defaults()),
                GeoData.empty());
        String json = AdminJsonWriter.settings(table);
        assertTrue(json.contains("\"mode\":\"global\""));
        assertTrue(json.contains("\"effectiveFinal\":\"proxy\""));
    }

    @Test
    public void testStatusJson() {
        RulesState state = new RulesState(Collections.emptyList(), RoutingSettings.defaults(),
                2, 1000L, null);
        GeoStatus status = new GeoStatus(false, null, 0L,
                new GeoFileStatus("geoip.dat", "/data/geoip.dat",
                        "https://example.test/geoip.dat", true, 10L, 5L, "abc"),
                new GeoFileStatus("geosite.dat", "/data/geosite.dat",
                        "https://example.test/geosite.dat", false, 0L, 0L, null),
                Collections.singleton("cn"), Collections.emptySet());
        String json = AdminJsonWriter.status(state, status);
        assertTrue(json.contains("\"version\":2"));
        assertTrue(json.contains("\"geoip\""));
        assertTrue(json.contains("\"absolutePath\":\"/data/geoip.dat\""));
        assertTrue(json.contains("\"missingGeositeCodes\":[]"));
    }

    @Test
    public void testGeoCodesJsonSortedWithCounts() {
        Map<String, List<GeoDomain>> sites = new HashMap<>();
        sites.put("cn", Arrays.asList(
                new GeoDomain(GeoDomainType.DOMAIN, "baidu.com"),
                new GeoDomain(GeoDomainType.DOMAIN, "qq.com")));
        sites.put("ads", Collections.singletonList(
                new GeoDomain(GeoDomainType.DOMAIN, "doubleclick.net")));
        Map<String, GeoIpEntry> ips = new HashMap<>();
        ips.put("cn", new GeoIpEntry(Arrays.asList(
                CidrBlock.parse("1.2.3.0/24"),
                CidrBlock.parse("10.0.0.0/8")), false));
        ips.put("us", new GeoIpEntry(Collections.singletonList(
                CidrBlock.parse("8.8.8.0/24")), false));
        GeoData data = new GeoData(sites, ips);

        String json = AdminJsonWriter.geoCodes(data);
        assertEquals("{\"geoip\":[{\"code\":\"cn\",\"count\":2},{\"code\":\"us\",\"count\":1}],"
                + "\"geosite\":[{\"code\":\"ads\",\"count\":1},{\"code\":\"cn\",\"count\":2}]}", json);
    }
}
