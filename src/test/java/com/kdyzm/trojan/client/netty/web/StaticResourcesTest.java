package com.kdyzm.trojan.client.netty.web;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class StaticResourcesTest {

    @Test
    public void testLoadConfigPage() {
        byte[] page = StaticResources.load("/config.html", "fallback".getBytes(StandardCharsets.UTF_8));
        String html = new String(page, StandardCharsets.UTF_8);
        assertTrue(html.contains("trojan-client 规则配置"));
        assertTrue(html.contains("/api/rules"));
    }

    @Test
    public void testMissingResourceUsesFallback() {
        byte[] fallback = "fallback".getBytes(StandardCharsets.UTF_8);
        assertEquals("fallback", new String(
                StaticResources.load("/not-exists.html", fallback), StandardCharsets.UTF_8));
    }
}
