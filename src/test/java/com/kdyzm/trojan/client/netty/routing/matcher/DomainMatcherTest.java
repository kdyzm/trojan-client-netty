package com.kdyzm.trojan.client.netty.routing.matcher;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DomainMatcherTest {

    @Test
    public void testSuffixRequiresDotBoundary() {
        assertTrue(DomainMatcher.suffix("google.com", "google.com"));
        assertTrue(DomainMatcher.suffix("www.google.com", "google.com"));
        assertFalse(DomainMatcher.suffix("evilgoogle.com", "google.com"));
    }

    @Test
    public void testNormalize() {
        assertEquals("example.com", DomainMatcher.normalize("Example.COM."));
    }

    @Test
    public void testNormalizeStripsLeadingDot() {
        assertEquals("example.com", DomainMatcher.normalize(".Example.COM."));
    }

    @Test
    public void testSuffixSetWalksLabels() {
        SuffixSet set = SuffixSet.of(Arrays.asList("google.com", "cn"));
        assertTrue(set.containsSuffix("www.google.com"));
        assertTrue(set.containsSuffix("a.b.cn"));
        assertFalse(set.containsSuffix("evilgoogle.com"));
        assertFalse(set.containsSuffix("example.org"));
    }
}
