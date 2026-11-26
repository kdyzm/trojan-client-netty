package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.routing.matcher.CidrBlock;
import org.junit.Test;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GeoDataTest {

    private GeoData data() {
        Map<String, List<GeoDomain>> sites = new HashMap<>();
        sites.put("cn", Arrays.asList(
                new GeoDomain(GeoDomainType.DOMAIN, "baidu.com"),
                new GeoDomain(GeoDomainType.FULL, "qq.com"),
                new GeoDomain(GeoDomainType.PLAIN, "google"),
                new GeoDomain(GeoDomainType.REGEX, "^.*[.]cn$")));
        Map<String, GeoIpEntry> ips = new HashMap<>();
        ips.put("cn", new GeoIpEntry(Arrays.asList(
                CidrBlock.parse("1.2.3.0/24"),
                CidrBlock.parse("10.0.0.0/8")), false));
        ips.put("not-cn", new GeoIpEntry(Collections.singletonList(
                CidrBlock.parse("1.2.3.0/24")), true));
        return new GeoData(sites, ips);
    }

    @Test
    public void testSiteTypes() {
        GeoData data = data();
        assertTrue(data.matchSite("cn", "www.baidu.com"));
        assertFalse(data.matchSite("cn", "evilbaidu.com"));
        assertTrue(data.matchSite("cn", "qq.com"));
        assertFalse(data.matchSite("cn", "www.qq.com"));
        assertTrue(data.matchSite("cn", "mygoogleapis.com"));
        assertTrue(data.matchSite("cn", "example.cn"));
        assertFalse(data.matchSite("missing", "baidu.com"));
    }

    @Test
    public void testGeoIpWithNestedRanges() throws Exception {
        GeoData data = data();
        assertTrue(data.matchIp("cn", InetAddress.getByName("1.2.3.4")));
        assertTrue(data.matchIp("cn", InetAddress.getByName("10.9.9.9")));
        assertFalse(data.matchIp("cn", InetAddress.getByName("1.2.4.4")));
    }

    @Test
    public void testReverseMatch() throws Exception {
        GeoData data = data();
        assertFalse(data.matchIp("not-cn", InetAddress.getByName("1.2.3.4")));
        assertTrue(data.matchIp("not-cn", InetAddress.getByName("8.8.8.8")));
    }

    @Test
    public void testPreparePrebuildsWithoutChangingResult() {
        GeoData data = data();
        data.prepare(Collections.singleton("cn"), Collections.singleton("cn"));
        assertTrue(data.matchSite("cn", "baidu.com"));
        assertTrue(data.siteCodes().contains("cn"));
        assertTrue(data.ipCodes().contains("cn"));
    }
}
