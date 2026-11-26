package com.kdyzm.trojan.client.netty.routing;

import com.kdyzm.trojan.client.netty.geo.GeoData;
import org.junit.Test;

import java.net.InetAddress;
import java.util.Arrays;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CompiledRuleTest {

    private CompiledRule compile(String line) {
        return RuleCompiler.compile(Arrays.asList(RuleParser.parse(line))).get(0);
    }

    @Test
    public void testDomainSuffixBoundary() {
        CompiledRule rule = compile("DOMAIN-SUFFIX,google.com,PROXY");
        assertTrue(rule.matchesDomain("www.google.com", GeoData.empty()));
        assertFalse(rule.matchesDomain("evilgoogle.com", GeoData.empty()));
    }

    @Test
    public void testDomainSuffixWithLeadingDotValue() {
        CompiledRule rule = compile("DOMAIN-SUFFIX,.google.com,PROXY");
        assertTrue(rule.matchesDomain("www.google.com", GeoData.empty()));
        assertTrue(rule.matchesDomain("google.com", GeoData.empty()));
        assertFalse(rule.matchesDomain("evilgoogle.com", GeoData.empty()));
    }

    @Test
    public void testDomainExact() {
        CompiledRule rule = compile("DOMAIN,google.com,PROXY");
        assertTrue(rule.matchesDomain("google.com", GeoData.empty()));
        assertFalse(rule.matchesDomain("www.google.com", GeoData.empty()));
    }

    @Test
    public void testKeyword() {
        CompiledRule rule = compile("DOMAIN-KEYWORD,google,PROXY");
        assertTrue(rule.matchesDomain("mygoogleapis.com", GeoData.empty()));
        assertFalse(rule.matchesDomain("example.com", GeoData.empty()));
    }

    @Test
    public void testRegexCaseInsensitive() {
        CompiledRule rule = compile("DOMAIN-REGEX,^.*[.]cn$,DIRECT");
        assertTrue(rule.matchesDomain("WWW.Example.CN", GeoData.empty()));
        assertFalse(rule.matchesDomain("example.com", GeoData.empty()));
    }

    @Test
    public void testIpCidr() throws Exception {
        CompiledRule rule = compile("IP-CIDR,192.168.0.0/16,DIRECT");
        assertTrue(rule.matchesIp(InetAddress.getByName("192.168.1.1"), GeoData.empty()));
        assertFalse(rule.matchesIp(InetAddress.getByName("10.0.0.1"), GeoData.empty()));
    }
}
