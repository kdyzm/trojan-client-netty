package com.kdyzm.trojan.client.netty.web;

import com.kdyzm.trojan.client.netty.geo.GeoFileStatus;
import com.kdyzm.trojan.client.netty.geo.GeoStatus;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.routing.RoutingTable;
import com.kdyzm.trojan.client.netty.geo.GeoData;
import com.kdyzm.trojan.client.netty.rules.RulesState;
import org.junit.Test;

import java.util.Collections;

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
                new GeoFileStatus("geoip.dat", "https://example.test/geoip.dat", true, 10L, 5L, "abc"),
                new GeoFileStatus("geosite.dat", "https://example.test/geosite.dat", false, 0L, 0L, null),
                Collections.singleton("cn"), Collections.emptySet());
        String json = AdminJsonWriter.status(state, status);
        assertTrue(json.contains("\"version\":2"));
        assertTrue(json.contains("\"geoip\""));
        assertTrue(json.contains("\"missingGeositeCodes\":[]"));
    }
}
