package com.kdyzm.trojan.client.netty.routing;

import com.kdyzm.trojan.client.netty.dns.DnsResolver;
import com.kdyzm.trojan.client.netty.geo.GeoData;
import com.kdyzm.trojan.client.netty.geo.GeoDomain;
import com.kdyzm.trojan.client.netty.geo.GeoDomainType;
import com.kdyzm.trojan.client.netty.geo.GeoIpEntry;
import com.kdyzm.trojan.client.netty.routing.matcher.CidrBlock;
import org.junit.Test;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;

public class RuleEngineTest {

    private static final class FakeDns implements DnsResolver {
        private final AtomicInteger calls = new AtomicInteger();
        private final CompletableFuture<List<InetAddress>> result;

        private FakeDns(CompletableFuture<List<InetAddress>> result) {
            this.result = result;
        }

        @Override
        public CompletableFuture<List<InetAddress>> resolve(String host) {
            calls.incrementAndGet();
            return result;
        }
    }

    private RoutingTable table(String mode, String finalValue, String strategy, GeoData geo, String... lines) {
        List<RoutingRule> rules = lines.length == 0
                ? Collections.<RoutingRule>emptyList()
                : RuleParser.parseAll(String.join(System.lineSeparator(), lines));
        RoutingSettings settings = RoutingSettings.parse(mode, finalValue, strategy, RoutingSettings.defaults());
        return new RoutingTable(RuleCompiler.compile(rules), settings, geo);
    }

    private RoutingDecision decide(RoutingTable table, FakeDns dns, String host) throws Exception {
        RuleEngine engine = new RuleEngine(() -> table, dns);
        return engine.decide(host, 443).get(2, TimeUnit.SECONDS);
    }

    @Test
    public void testGlobalModeUnmatchedProxy() throws Exception {
        RoutingTable table = table("global", "direct", "as-is", GeoData.empty());
        assertEquals(RoutingDecision.PROXY, decide(table, new FakeDns(null), "unknown.org"));
    }

    @Test
    public void testRuleModeUsesFinal() throws Exception {
        RoutingTable table = table("rule", "proxy", "as-is", GeoData.empty());
        assertEquals(RoutingDecision.PROXY, decide(table, new FakeDns(null), "unknown.org"));
    }

    @Test
    public void testDirectModeKeepsOnlyBlockRules() throws Exception {
        RoutingTable table = table("direct", "proxy", "as-is", GeoData.empty(),
                "DOMAIN,blocked.com,BLOCK",
                "DOMAIN,proxy.com,PROXY");
        assertEquals(RoutingDecision.BLOCK, decide(table, new FakeDns(null), "blocked.com"));
        assertEquals(RoutingDecision.DIRECT, decide(table, new FakeDns(null), "proxy.com"));
        assertEquals(RoutingDecision.DIRECT, decide(table, new FakeDns(null), "unknown.org"));
    }

    @Test
    public void testOrderedFirstMatch() throws Exception {
        RoutingTable table = table("rule", "proxy", "as-is", GeoData.empty(),
                "DOMAIN-SUFFIX,google.com,DIRECT",
                "DOMAIN-SUFFIX,www.google.com,BLOCK");
        assertEquals(RoutingDecision.DIRECT, decide(table, new FakeDns(null), "www.google.com"));
    }

    @Test
    public void testSuffixBoundaryDoesNotMatchLookalike() throws Exception {
        RoutingTable table = table("rule", "direct", "as-is", GeoData.empty(),
                "DOMAIN-SUFFIX,google.com,PROXY");
        assertEquals(RoutingDecision.DIRECT, decide(table, new FakeDns(null), "evilgoogle.com"));
    }

    @Test
    public void testLiteralIpMatchesIpCidr() throws Exception {
        RoutingTable table = table("rule", "direct", "as-is", GeoData.empty(),
                "IP-CIDR,192.168.0.0/16,PROXY");
        assertEquals(RoutingDecision.PROXY, decide(table, new FakeDns(null), "192.168.1.1"));
    }

    @Test
    public void testIpv6LiteralMatchesIpCidr6() throws Exception {
        RoutingTable table = table("rule", "direct", "as-is", GeoData.empty(),
                "IP-CIDR6,2001:db8::/32,BLOCK");
        assertEquals(RoutingDecision.BLOCK, decide(table, new FakeDns(null), "2001:db8::1"));
    }

    @Test
    public void testAsIsDoesNotResolve() throws Exception {
        FakeDns dns = new FakeDns(new CompletableFuture<List<InetAddress>>());
        RoutingTable table = table("rule", "direct", "as-is", GeoData.empty());
        assertEquals(RoutingDecision.DIRECT, decide(table, dns, "example.com"));
        assertEquals(0, dns.calls.get());
    }

    @Test
    public void testIpIfNonMatchResolvesAndMatchesGeoIp() throws Exception {
        Map<String, GeoIpEntry> ips = new HashMap<>();
        ips.put("cn", new GeoIpEntry(Collections.singletonList(CidrBlock.parse("1.2.3.0/24")), false));
        GeoData geo = new GeoData(Collections.<String, List<GeoDomain>>emptyMap(), ips);
        CompletableFuture<List<InetAddress>> resolved = new CompletableFuture<>();
        resolved.complete(Collections.singletonList(InetAddress.getByName("1.2.3.4")));
        FakeDns dns = new FakeDns(resolved);
        RoutingTable table = table("rule", "proxy", "ip-if-non-match", geo,
                "GEOIP,cn,DIRECT");
        assertEquals(RoutingDecision.DIRECT, decide(table, dns, "example.com"));
        assertEquals(1, dns.calls.get());
    }

    @Test
    public void testDnsFailureFallsBackToDefault() throws Exception {
        CompletableFuture<List<InetAddress>> failed = new CompletableFuture<>();
        failed.completeExceptionally(new RuntimeException("dns down"));
        FakeDns dns = new FakeDns(failed);
        RoutingTable table = table("rule", "proxy", "ip-if-non-match", GeoData.empty(),
                "GEOIP,cn,DIRECT");
        assertEquals(RoutingDecision.PROXY, decide(table, dns, "example.com"));
    }

    @Test
    public void testGeoSiteDomainRule() throws Exception {
        Map<String, List<GeoDomain>> sites = new HashMap<>();
        sites.put("cn", Arrays.asList(new GeoDomain(GeoDomainType.DOMAIN, "baidu.com")));
        GeoData geo = new GeoData(sites, Collections.<String, GeoIpEntry>emptyMap());
        RoutingTable table = table("rule", "proxy", "as-is", geo,
                "GEOSITE,cn,DIRECT");
        assertEquals(RoutingDecision.DIRECT, decide(table, new FakeDns(null), "www.baidu.com"));
    }

    @Test
    public void testNullGeoDataGeoIpRuleFallsBackOnDomainTarget() throws Exception {
        CompletableFuture<List<InetAddress>> resolved = new CompletableFuture<>();
        resolved.complete(Collections.singletonList(InetAddress.getByName("1.2.3.4")));
        FakeDns dns = new FakeDns(resolved);
        RoutingTable table = new RoutingTable(
                RuleCompiler.compile(RuleParser.parseAll("GEOIP,cn,DIRECT")),
                RoutingSettings.parse("rule", "proxy", "ip-if-non-match", RoutingSettings.defaults()),
                null);
        assertEquals(RoutingDecision.PROXY, decide(table, dns, "example.com"));
        assertEquals(1, dns.calls.get());
    }

    @Test
    public void testNullGeoDataGeoIpRuleFallsBackOnLiteralIp() throws Exception {
        RoutingTable table = new RoutingTable(
                RuleCompiler.compile(RuleParser.parseAll("GEOIP,cn,DIRECT")),
                RoutingSettings.parse("rule", "proxy", "ip-if-non-match", RoutingSettings.defaults()),
                null);
        assertEquals(RoutingDecision.PROXY, decide(table, new FakeDns(null), "1.2.3.4"));
    }

    @Test
    public void testNullGeoDataGeoSiteRuleFallsBackOnDomainTarget() throws Exception {
        RoutingTable table = new RoutingTable(
                RuleCompiler.compile(RuleParser.parseAll("GEOSITE,cn,DIRECT")),
                RoutingSettings.parse("rule", "proxy", "as-is", RoutingSettings.defaults()),
                null);
        assertEquals(RoutingDecision.PROXY, decide(table, new FakeDns(null), "www.baidu.com"));
    }

    @Test
    public void testPacAliasParsedAsRuleMode() {
        RoutingSettings settings = RoutingSettings.parse("pac", "direct", "as-is", RoutingSettings.defaults());
        assertEquals(RoutingMode.RULE, settings.getMode());
    }
}
