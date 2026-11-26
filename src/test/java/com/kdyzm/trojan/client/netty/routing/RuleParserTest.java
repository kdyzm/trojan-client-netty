package com.kdyzm.trojan.client.netty.routing;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class RuleParserTest {

    private static String lines(String... items) {
        return String.join(System.lineSeparator(), items);
    }

    @Test
    public void testParseBasicRule() {
        RoutingRule rule = RuleParser.parse("DOMAIN-SUFFIX,google.com,PROXY");
        assertEquals(RuleType.DOMAIN_SUFFIX, rule.getType());
        assertEquals("google.com", rule.getValue());
        assertEquals(RoutingDecision.PROXY, rule.getAction());
        assertEquals("DOMAIN-SUFFIX,google.com,PROXY", rule.toLine());
    }

    @Test
    public void testCaseAndWhitespaceInsensitive() {
        RoutingRule rule = RuleParser.parse("  domain , Example.COM , direct ");
        assertEquals(RuleType.DOMAIN, rule.getType());
        assertEquals("example.com", rule.getValue());
        assertEquals(RoutingDecision.DIRECT, rule.getAction());
    }

    @Test
    public void testDomainSuffixValueStripsLeadingDot() {
        RoutingRule rule = RuleParser.parse("DOMAIN-SUFFIX,.google.com,PROXY");
        assertEquals("google.com", rule.getValue());
    }

    @Test
    public void testDomainValueStripsTrailingDot() {
        RoutingRule rule = RuleParser.parse("DOMAIN,Example.COM.,PROXY");
        assertEquals("example.com", rule.getValue());
    }

    @Test
    public void testRuleValueEmptyAfterNormalizationRejected() {
        try {
            RuleParser.parse("DOMAIN-SUFFIX,.,PROXY");
            fail("归一化后为空的规则值应被拒绝");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("规则值"));
        }
    }

    @Test
    public void testValueMayContainCommas() {
        RoutingRule rule = RuleParser.parse("DOMAIN-REGEX,^a{1,3}$,DIRECT");
        assertEquals(RuleType.DOMAIN_REGEX, rule.getType());
        assertEquals("^a{1,3}$", rule.getValue());
        assertEquals(RoutingDecision.DIRECT, rule.getAction());
    }

    @Test
    public void testCommentsAndBlankLinesSkippedWithLineNumbers() {
        List<RoutingRule> rules = RuleParser.parseAll(lines(
                "# 注释",
                "",
                "DOMAIN,example.com,PROXY",
                "GEOSITE,category-ads-all,BLOCK"
        ));
        assertEquals(2, rules.size());
    }

    @Test
    public void testInvalidLineReportsLineNumber() {
        try {
            RuleParser.parseAll(lines(
                    "DOMAIN,example.com,PROXY",
                    "NOT-A-TYPE,example.com,PROXY"
            ));
            fail("应当抛出 RuleParseException");
        } catch (RuleParseException e) {
            assertEquals(2, e.getLineNumber());
        }
    }

    @Test
    public void testUnknownActionRejected() {
        try {
            RuleParser.parse("DOMAIN,example.com,FORWARD");
            fail("应当拒绝未知动作");
        } catch (IllegalArgumentException e) {
            assertEquals(true, e.getMessage().contains("FORWARD"));
        }
    }

    @Test
    public void testInvalidCidrRejected() {
        try {
            RuleParser.parse("IP-CIDR,999.1.1.1/24,DIRECT");
            fail("应当拒绝非法 CIDR");
        } catch (IllegalArgumentException e) {
            assertEquals(true, e.getMessage().contains("CIDR"));
        }
    }

    @Test
    public void testCidrFamilyMismatchRejected() {
        try {
            RuleParser.parse("IP-CIDR,2001:db8::/32,DIRECT");
            fail("IP-CIDR 不应接受 IPv6");
        } catch (IllegalArgumentException e) {
            assertEquals(true, e.getMessage().contains("IP-CIDR"));
        }
    }

    @Test
    public void testInvalidRegexRejected() {
        try {
            RuleParser.parse("DOMAIN-REGEX,[,DIRECT");
            fail("应当拒绝非法正则");
        } catch (IllegalArgumentException e) {
            assertEquals(true, e.getMessage().contains("正则"));
        }
    }

    @Test
    public void testGeoCodeRejectsSpaces() {
        try {
            RuleParser.parse("GEOSITE,bad code,PROXY");
            fail("应当拒绝非法 Geo code");
        } catch (IllegalArgumentException e) {
            assertEquals(true, e.getMessage().contains("GEOSITE"));
        }
    }
}
