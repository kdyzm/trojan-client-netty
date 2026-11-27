package com.kdyzm.trojan.client.netty.geo;

import org.junit.Test;

import java.net.URI;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GeoDownloadSettingsTest {

    @Test
    public void testDirectClearsProxyFields() {
        GeoDownloadSettings settings = new GeoDownloadSettings(GeoDownloadSettings.Mode.DIRECT,
                "http://127.0.0.1:7890", "alice", "secret");
        assertEquals("", settings.getProxyUrl());
        assertEquals("", settings.getProxyUsername());
        assertEquals("", settings.getProxyPassword());
        assertFalse(settings.requiresProxy());
        assertFalse(settings.hasCredentials());
    }

    @Test
    public void testLocalModeUsesConfiguredHttpPort() {
        GeoDownloadSettings settings = new GeoDownloadSettings(GeoDownloadSettings.Mode.LOCAL_HTTP,
                "http://ignored:9999", "", "");
        URI uri = settings.proxyUri(10809);
        assertEquals("http://127.0.0.1:10809", uri.toString());
    }

    @Test
    public void testCustomModeTrimsUrl() {
        GeoDownloadSettings settings = new GeoDownloadSettings(GeoDownloadSettings.Mode.CUSTOM_HTTP,
                "  http://127.0.0.1:7890  ", " alice ", "secret");
        assertEquals("http://127.0.0.1:7890", settings.getProxyUrl());
        assertEquals("alice", settings.getProxyUsername());
        assertEquals("secret", settings.getProxyPassword());
        assertTrue(settings.requiresProxy());
        assertTrue(settings.hasCredentials());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testCustomModeRejectsNonHttpScheme() {
        new GeoDownloadSettings(GeoDownloadSettings.Mode.CUSTOM_HTTP, "socks5://127.0.0.1:7890", "", "");
    }

    @Test(expected = IllegalArgumentException.class)
    public void testCustomModeRejectsPath() {
        new GeoDownloadSettings(GeoDownloadSettings.Mode.CUSTOM_HTTP, "http://127.0.0.1:7890/proxy", "", "");
    }

    @Test(expected = IllegalArgumentException.class)
    public void testCustomModeRejectsUserInfo() {
        new GeoDownloadSettings(GeoDownloadSettings.Mode.CUSTOM_HTTP, "http://alice:secret@127.0.0.1:7890", "", "");
    }

    @Test(expected = IllegalArgumentException.class)
    public void testCustomModeRejectsOutOfRangePort() {
        new GeoDownloadSettings(GeoDownloadSettings.Mode.CUSTOM_HTTP, "http://127.0.0.1:99999", "", "");
    }

    @Test(expected = IllegalArgumentException.class)
    public void testCustomModeRejectsZeroPort() {
        new GeoDownloadSettings(GeoDownloadSettings.Mode.CUSTOM_HTTP, "http://127.0.0.1:0", "", "");
    }

    @Test(expected = IllegalArgumentException.class)
    public void testPasswordRequiresUsername() {
        new GeoDownloadSettings(GeoDownloadSettings.Mode.CUSTOM_HTTP, "http://127.0.0.1:7890", "", "secret");
    }

    @Test(expected = IllegalArgumentException.class)
    public void testUnknownModeRejected() {
        GeoDownloadSettings.Mode.parse("socks5");
    }
}
