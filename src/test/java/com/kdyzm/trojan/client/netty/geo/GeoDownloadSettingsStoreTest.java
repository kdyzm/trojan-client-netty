package com.kdyzm.trojan.client.netty.geo;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GeoDownloadSettingsStoreTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File settingsFile() throws Exception {
        return new File(tempFolder.getRoot(), "geo-settings.yml");
    }

    @Test
    public void testMissingFileFallsBackToDirect() throws Exception {
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(settingsFile().toPath());
        store.initialize();
        assertEquals(GeoDownloadSettings.Mode.DIRECT, store.current().getMode());
    }

    @Test
    public void testSaveAndReloadPreservesCredentials() throws Exception {
        File file = settingsFile();
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(file.toPath());
        store.save(new GeoDownloadSettings(GeoDownloadSettings.Mode.CUSTOM_HTTP,
                "http://127.0.0.1:7890", "alice", "secret"));

        GeoDownloadSettingsStore reloaded = new GeoDownloadSettingsStore(file.toPath());
        reloaded.initialize();
        assertEquals(GeoDownloadSettings.Mode.CUSTOM_HTTP, reloaded.current().getMode());
        assertEquals("http://127.0.0.1:7890", reloaded.current().getProxyUrl());
        assertEquals("alice", reloaded.current().getProxyUsername());
        assertTrue(reloaded.current().isPasswordSet());

        String yaml = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        assertTrue(yaml.contains("version: 1"));
        assertTrue(yaml.contains("mode: custom-http"));
    }

    @Test
    public void testBlankPasswordKeepsPreviousPassword() throws Exception {
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(settingsFile().toPath());
        store.saveFromApi("custom-http", "http://127.0.0.1:7890", "alice", "secret", false);

        store.saveFromApi("custom-http", "http://127.0.0.1:7891", "alice", "", false);
        assertTrue(store.current().isPasswordSet());
        assertEquals("http://127.0.0.1:7891", store.current().getProxyUrl());

        store.saveFromApi("custom-http", "http://127.0.0.1:7891", "alice", "", true);
        assertFalse(store.current().isPasswordSet());
    }

    @Test
    public void testChangingUsernameDropsOldPassword() throws Exception {
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(settingsFile().toPath());
        store.saveFromApi("custom-http", "http://127.0.0.1:7890", "alice", "secret", false);

        store.saveFromApi("custom-http", "http://127.0.0.1:7890", "bob", "", false);
        assertEquals("bob", store.current().getProxyUsername());
        assertFalse(store.current().isPasswordSet());
    }

    @Test
    public void testLocalModeAllowsClearingUsernameAndPassword() throws Exception {
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(settingsFile().toPath());
        store.saveFromApi("custom-http", "http://127.0.0.1:7890", "alice", "secret", false);

        store.saveFromApi("local-http", "", "", "", false);
        assertEquals(GeoDownloadSettings.Mode.LOCAL_HTTP, store.current().getMode());
        assertFalse(store.current().hasCredentials());
        assertFalse(store.current().isPasswordSet());
    }

    @Test
    public void testDirectClearsCredentials() throws Exception {
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(settingsFile().toPath());
        store.saveFromApi("custom-http", "http://127.0.0.1:7890", "alice", "secret", false);

        store.saveFromApi("direct", "http://127.0.0.1:7890", "alice", "secret", false);
        assertEquals(GeoDownloadSettings.Mode.DIRECT, store.current().getMode());
        assertFalse(store.current().hasCredentials());
        assertFalse(store.current().isPasswordSet());
    }

    @Test
    public void testCorruptFileFallsBackToDirect() throws Exception {
        File file = settingsFile();
        Files.write(file.toPath(), "mode: [unclosed".getBytes(StandardCharsets.UTF_8));
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(file.toPath());
        store.initialize();
        assertEquals(GeoDownloadSettings.Mode.DIRECT, store.current().getMode());
    }
}
