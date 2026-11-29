package com.kdyzm.trojan.client.netty.geo;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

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

    @Test
    public void testCorruptFileDisablesScheduleInsteadOfReenabling() throws Exception {
        File file = settingsFile();
        Files.write(file.toPath(), "mode: [unclosed".getBytes(StandardCharsets.UTF_8));
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(file.toPath());
        store.initialize();
        //解析失败时不能被 intervalHours 回退成“每天更新”
        assertNotNull(store.currentSchedule());
        assertFalse(store.currentSchedule().isEnabled());
        assertFalse(store.scheduleOr(24).isEnabled());
    }

    @Test
    public void testQuoteScheduleCronKeepsEmptyValueAndComment() {
        String empty = "scheduleCron:" + System.lineSeparator() + "scheduleEnabled: true";
        assertEquals(empty, GeoDownloadSettingsStore.quoteScheduleCron(empty));

        assertEquals("scheduleCron: '0 0 3 * * ?' # daily",
                GeoDownloadSettingsStore.quoteScheduleCron("scheduleCron: 0 0 3 * * ? # daily"));
        assertEquals("scheduleCron: '* * * * * ?'",
                GeoDownloadSettingsStore.quoteScheduleCron("scheduleCron: * * * * * ?"));
    }

    @Test
    public void testUnquotedCronWithInlineCommentLoads() throws Exception {
        File file = settingsFile();
        Files.write(file.toPath(),
                ("mode: direct" + System.lineSeparator()
                        + "scheduleEnabled: true" + System.lineSeparator()
                        + "scheduleCron: 0 0 3 * * ? # daily" + System.lineSeparator())
                        .getBytes(StandardCharsets.UTF_8));
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(file.toPath());
        store.initialize();
        assertNotNull(store.currentSchedule());
        assertEquals("0 0 3 * * ?", store.currentSchedule().getCron());
    }

    @Test
    public void testMissingScheduleFallsBackToIntervalHours() throws Exception {
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(settingsFile().toPath());
        store.initialize();
        assertEquals(null, store.currentSchedule());

        assertFalse(store.scheduleOr(0).isEnabled());
        GeoUpdateSchedule hourly = store.scheduleOr(6);
        assertTrue(hourly.isEnabled());
        assertEquals("0 0 0/6 * * ?", hourly.getCron());
        GeoUpdateSchedule daily = store.scheduleOr(24);
        assertTrue(daily.isEnabled());
        assertEquals(GeoUpdateSchedule.DEFAULT_CRON, daily.getCron());
        GeoUpdateSchedule weekly = store.scheduleOr(168);
        assertEquals("0 0 3 1/7 * ?", weekly.getCron());
    }

    @Test
    public void testScheduleRoundTripPreservesDownloadSettings() throws Exception {
        File file = settingsFile();
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(file.toPath());
        store.saveFromApi("custom-http", "http://127.0.0.1:7890", "alice", "secret", false);
        store.saveSchedule(true, "0 0/30 * * * ?");

        GeoDownloadSettingsStore reloaded = new GeoDownloadSettingsStore(file.toPath());
        reloaded.initialize();
        assertNotNull(reloaded.currentSchedule());
        assertTrue(reloaded.currentSchedule().isEnabled());
        assertEquals("0 0/30 * * * ?", reloaded.currentSchedule().getCron());
        assertEquals(GeoDownloadSettings.Mode.CUSTOM_HTTP, reloaded.current().getMode());
        assertEquals("alice", reloaded.current().getProxyUsername());
        assertTrue(reloaded.current().isPasswordSet());

        reloaded.saveFromApi("local-http", "", "", "", false);
        GeoDownloadSettingsStore second = new GeoDownloadSettingsStore(file.toPath());
        second.initialize();
        assertEquals("0 0/30 * * * ?", second.currentSchedule().getCron());
        assertEquals(GeoDownloadSettings.Mode.LOCAL_HTTP, second.current().getMode());
    }

    @Test
    public void testInvalidScheduleRejectedAndNotSaved() throws Exception {
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(settingsFile().toPath());
        store.saveSchedule(true, "0 0 3 * * ?");
        try {
            store.saveSchedule(true, "bad");
            fail("非法 cron 应被拒绝");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        assertEquals("0 0 3 * * ?", store.currentSchedule().getCron());
    }

    @Test
    public void testInvalidScheduleInFileFailsClosed() throws Exception {
        File file = settingsFile();
        Files.write(file.toPath(),
                ("mode: direct" + System.lineSeparator()
                        + "scheduleEnabled: true" + System.lineSeparator()
                        + "scheduleCron: 'bad cron'" + System.lineSeparator())
                        .getBytes(StandardCharsets.UTF_8));
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(file.toPath());
        store.initialize();
        assertNotNull(store.currentSchedule());
        assertFalse("无效配置不能回退到 intervalHours 把默认更新重新打开",
                store.currentSchedule().isEnabled());
    }

    @Test
    public void testDisabledScheduleWithoutCronStaysDisabled() throws Exception {
        File file = settingsFile();
        Files.write(file.toPath(),
                ("mode: direct" + System.lineSeparator()
                        + "scheduleEnabled: false" + System.lineSeparator())
                        .getBytes(StandardCharsets.UTF_8));
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(file.toPath());
        store.initialize();
        assertNotNull(store.currentSchedule());
        assertFalse(store.currentSchedule().isEnabled());
        assertFalse(store.scheduleOr(24).isEnabled());
    }

    @Test
    public void testUnquotedCronDoesNotBreakFile() throws Exception {
        File file = settingsFile();
        Files.write(file.toPath(),
                ("mode: custom-http" + System.lineSeparator()
                        + "proxyUrl: http://127.0.0.1:7890" + System.lineSeparator()
                        + "proxyUsername: alice" + System.lineSeparator()
                        + "proxyPassword: secret" + System.lineSeparator()
                        + "scheduleEnabled: true" + System.lineSeparator()
                        + "scheduleCron: * * * * * ?" + System.lineSeparator())
                        .getBytes(StandardCharsets.UTF_8));
        GeoDownloadSettingsStore store = new GeoDownloadSettingsStore(file.toPath());
        store.initialize();
        assertEquals(GeoDownloadSettings.Mode.CUSTOM_HTTP, store.current().getMode());
        assertEquals("http://127.0.0.1:7890", store.current().getProxyUrl());
        assertTrue(store.current().isPasswordSet());
        assertNotNull(store.currentSchedule());
        assertTrue(store.currentSchedule().isEnabled());
        assertEquals("* * * * * ?", store.currentSchedule().getCron());
    }
}
