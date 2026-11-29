package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.properties.DataPaths;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.routing.RoutingTable;
import com.kdyzm.trojan.client.netty.routing.RuleCompiler;
import com.kdyzm.trojan.client.netty.routing.RuleParser;
import com.kdyzm.trojan.client.netty.rules.ConfigExecutor;
import com.kdyzm.trojan.client.netty.rules.RoutingRegistry;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.kdyzm.trojan.client.netty.geo.ProtoTestUtil.bytes;
import static com.kdyzm.trojan.client.netty.geo.ProtoTestUtil.concat;
import static com.kdyzm.trojan.client.netty.geo.ProtoTestUtil.number;
import static com.kdyzm.trojan.client.netty.geo.ProtoTestUtil.string;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class GeoManagerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private byte[] geoSiteData() {
        byte[] domain = concat(number(1, 2), string(2, "baidu.com"));
        byte[] site = concat(string(1, "cn"), bytes(2, domain));
        return bytes(1, site);
    }

    private byte[] geoIpData() {
        byte[] cidr = concat(bytes(1, new byte[]{1, 2, 3, 0}), number(2, 24));
        byte[] ip = concat(string(1, "cn"), bytes(2, cidr), number(3, 0));
        return bytes(1, ip);
    }

    private byte[] oldGeoSiteData() {
        byte[] domain = concat(number(1, 2), string(2, "old.example"));
        byte[] site = concat(string(1, "old"), bytes(2, domain));
        return bytes(1, site);
    }

    private byte[] oldGeoIpData() {
        byte[] cidr = concat(bytes(1, new byte[]{9, 9, 9, 0}), number(2, 24));
        byte[] ip = concat(string(1, "old"), bytes(2, cidr), number(3, 0));
        return bytes(1, ip);
    }

    private ConfigProperties props() throws IOException {
        ConfigProperties props = new ConfigProperties();
        props.setGeoipPath(new File(tempFolder.getRoot(), "geoip.dat").getAbsolutePath());
        props.setGeositePath(new File(tempFolder.getRoot(), "geosite.dat").getAbsolutePath());
        props.setGeoipUrl("https://example.test/geoip.dat");
        props.setGeositeUrl("https://example.test/geosite.dat");
        props.setGeoUpdateIntervalHours(0);
        props.setGeoDownloadTimeoutMillis(2000);
        return props;
    }

    private RoutingRegistry registryWithGeoRules() {
        RoutingRegistry registry = new RoutingRegistry();
        registry.rebuildRules(RuleParser.parseAll(
                "GEOSITE,cn,DIRECT" + System.lineSeparator() + "GEOIP,cn,DIRECT"),
                RoutingSettings.defaults());
        return registry;
    }

    @Test
    public void testUpdateDownloadsAndPublishes() throws Exception {
        ConfigProperties props = props();
        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        GeoDownloader downloader = (url, maxBytes) -> url.endsWith("geosite.dat") ? geoSiteData() : geoIpData();
        GeoManager manager = manager(props, registry, executor, downloader);
        try {
            manager.initialize();
            manager.startScheduler();
            waitUntilIdle(manager);
            assertTrue(new File(props.getGeositePath()).exists());
            assertTrue(registry.current().getGeoData().matchSite("cn", "www.baidu.com"));
            java.util.List<GeoUpdateRecord> history = manager.updateHistory(10);
            assertEquals(1, history.size());
            assertEquals(GeoUpdateRecord.TRIGGER_STARTUP, history.get(0).getTrigger());
            assertTrue(history.get(0).isSuccess());
            assertEquals("direct", history.get(0).getMode());
            assertEquals(geoIpData().length, history.get(0).getGeoipBytes());
            assertEquals(geoSiteData().length, history.get(0).getGeositeBytes());
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    @Test
    public void testDownloadFailureKeepsOldFiles() throws Exception {
        ConfigProperties props = props();
        Files.write(new File(props.getGeositePath()).toPath(), geoSiteData());
        Files.write(new File(props.getGeoipPath()).toPath(), geoIpData());
        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        GeoDownloader downloader = (url, maxBytes) -> { throw new IOException("network down"); };
        GeoManager manager = manager(props, registry, executor, downloader);
        try {
            manager.initialize();
            assertTrue(manager.updateNow());
            waitUntilIdle(manager);
            assertTrue(new File(props.getGeositePath()).exists());
            assertNotNull(manager.status().getLastError());
            java.util.List<GeoUpdateRecord> history = manager.updateHistory(10);
            assertEquals(1, history.size());
            assertFalse(history.get(0).isSuccess());
            assertEquals("network down", history.get(0).getError());
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    @Test
    public void testHistoryFailureDoesNotFailUpdate() throws Exception {
        ConfigProperties props = props();
        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        GeoDownloader downloader = (url, maxBytes) -> url.endsWith("geosite.dat") ? geoSiteData() : geoIpData();
        File base = tempFolder.getRoot();
        GeoDownloadSettingsStore settingsStore =
                new GeoDownloadSettingsStore(new File(base, "geo-settings.yml").toPath());
        GeoHistoryStore failingHistory = new GeoHistoryStore(new File(base, "geo-history.jsonl").toPath()) {
            @Override
            public synchronized void append(GeoUpdateRecord record) {
                throw new IllegalStateException("history down");
            }
        };
        GeoManager manager = new GeoManager(props, new DataPaths(props, base.getAbsolutePath()),
                registry, executor, downloader, settingsStore, failingHistory);
        try {
            manager.initialize();
            manager.startScheduler();
            waitUntilIdle(manager);
            assertTrue(new File(props.getGeositePath()).exists());
            assertTrue(new File(props.getGeoipPath()).exists());
            assertEquals(null, manager.status().getLastError());
            assertTrue(registry.current().getGeoData().matchSite("cn", "www.baidu.com"));
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    @Test
    public void testMissedScheduleTriggersStartupDownload() throws Exception {
        ConfigProperties props = props();
        props.setGeoUpdateIntervalHours(24);
        Files.write(new File(props.getGeositePath()).toPath(), oldGeoSiteData());
        Files.write(new File(props.getGeoipPath()).toPath(), oldGeoIpData());
        writeMeta(props, System.currentTimeMillis() - TimeUnit.DAYS.toMillis(3));
        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        GeoDownloader downloader = (url, maxBytes) -> {
            calls.incrementAndGet();
            return url.endsWith("geosite.dat") ? geoSiteData() : geoIpData();
        };
        GeoManager manager = manager(props, registry, executor, downloader);
        try {
            manager.initialize();
            manager.startScheduler();
            waitUntilIdle(manager);
            assertEquals(2, calls.get());
            assertEquals(GeoUpdateRecord.TRIGGER_STARTUP, manager.updateHistory(10).get(0).getTrigger());
            assertTrue(manager.nextRunMillis() > System.currentTimeMillis());
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    @Test
    public void testFreshScheduleWaitsForNextRun() throws Exception {
        ConfigProperties props = props();
        props.setGeoUpdateIntervalHours(24);
        Files.write(new File(props.getGeositePath()).toPath(), geoSiteData());
        Files.write(new File(props.getGeoipPath()).toPath(), geoIpData());
        writeMeta(props, System.currentTimeMillis());
        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        GeoDownloader downloader = (url, maxBytes) -> {
            calls.incrementAndGet();
            return url.endsWith("geosite.dat") ? geoSiteData() : geoIpData();
        };
        GeoManager manager = manager(props, registry, executor, downloader);
        try {
            manager.initialize();
            manager.startScheduler();
            Thread.sleep(200);
            assertEquals(0, calls.get());
            assertTrue(manager.nextRunMillis() > System.currentTimeMillis());
            assertTrue(manager.lastSuccessMillis() > 0);
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    @Test
    public void testSaveScheduleReschedulesAndDisableCancels() throws Exception {
        ConfigProperties props = props();
        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        GeoDownloader downloader = (url, maxBytes) -> url.endsWith("geosite.dat") ? geoSiteData() : geoIpData();
        GeoManager manager = manager(props, registry, executor, downloader);
        try {
            manager.initialize();
            manager.startScheduler();
            assertEquals(0L, manager.nextRunMillis());

            manager.saveUpdateSchedule(true, "0 0/30 * * * ?");
            assertTrue(manager.nextRunMillis() > System.currentTimeMillis());
            assertEquals("0 0/30 * * * ?", manager.updateSchedule().getCron());

            manager.saveUpdateSchedule(false, "0 0/30 * * * ?");
            assertEquals(0L, manager.nextRunMillis());
            assertFalse(manager.updateSchedule().isEnabled());

            try {
                manager.saveUpdateSchedule(true, "bad cron");
                org.junit.Assert.fail("非法 cron 应被拒绝");
            } catch (IllegalArgumentException expected) {
                // expected
            }

            //已过期的计划允许以禁用状态保存，否则用户无法停用一个过期计划
            manager.saveUpdateSchedule(false, "0 0 3 * * ? 2020");
            assertFalse(manager.updateSchedule().isEnabled());
            assertEquals("0 0 3 * * ? 2020", manager.updateSchedule().getCron());
            assertEquals(0L, manager.nextRunMillis());
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    @Test
    public void testPoisonScheduleRejectedAndPreviousKept() throws Exception {
        ConfigProperties props = props();
        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        GeoDownloader downloader = (url, maxBytes) -> url.endsWith("geosite.dat") ? geoSiteData() : geoIpData();
        GeoManager manager = manager(props, registry, executor, downloader);
        try {
            manager.initialize();
            manager.startScheduler();
            manager.saveUpdateSchedule(true, "0 0/30 * * * ?");
            long next = manager.nextRunMillis();
            assertTrue(next > 0);

            for (String cron : new String[]{"0 0 3 * L ?", "0 0 3 31 2 ?", "0 0 3 * * ? 1970-1970",
                    "0 0 3 * ? ?", "0 0 3 * * ? * *"}) {
                try {
                    manager.saveUpdateSchedule(true, cron);
                    org.junit.Assert.fail("应拒绝 cron: " + cron);
                } catch (IllegalArgumentException expected) {
                    // expected
                }
            }
            assertEquals("0 0/30 * * * ?", manager.updateSchedule().getCron());
            assertEquals(next, manager.nextRunMillis());
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    @Test
    public void testPreviewRejectsPoisonCron() throws Exception {
        ConfigProperties props = props();
        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        GeoDownloader downloader = (url, maxBytes) -> url.endsWith("geosite.dat") ? geoSiteData() : geoIpData();
        GeoManager manager = manager(props, registry, executor, downloader);
        try {
            for (String cron : new String[]{"0 0 3 * L ?", "0 0 3 31 2 ?", "bad cron"}) {
                try {
                    manager.previewRuns(cron, 5);
                    org.junit.Assert.fail("应拒绝 cron: " + cron);
                } catch (IllegalArgumentException expected) {
                    // expected
                }
            }
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    @Test
    public void testPreviewRunsReturnsFiveFutureTimes() throws Exception {
        ConfigProperties props = props();
        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        GeoDownloader downloader = (url, maxBytes) -> url.endsWith("geosite.dat") ? geoSiteData() : geoIpData();
        GeoManager manager = manager(props, registry, executor, downloader);
        try {
            java.util.List<Long> runs = manager.previewRuns("0 0 3 * * ?", 5);
            assertEquals(5, runs.size());
            long previous = System.currentTimeMillis();
            for (Long run : runs) {
                assertTrue(run > previous);
                previous = run;
            }
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    private void writeMeta(ConfigProperties props, long downloadedAt) throws IOException {
        File geoip = new File(props.getGeoipPath());
        Properties meta = new Properties();
        meta.setProperty(geoip.getAbsolutePath() + ".downloadedAt", String.valueOf(downloadedAt));
        meta.setProperty(new File(props.getGeositePath()).getAbsolutePath() + ".downloadedAt",
                String.valueOf(downloadedAt));
        File metaFile = new File(geoip.getParentFile(), "geo-meta.properties");
        try (java.io.OutputStream out = Files.newOutputStream(metaFile.toPath())) {
            meta.store(out, "test");
        }
    }

    @Test
    public void testConcurrentUpdateRejected() throws Exception {
        ConfigProperties props = props();
        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        GeoDownloader downloader = (url, maxBytes) -> {
            started.countDown();
            try {
                release.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return url.endsWith("geosite.dat") ? geoSiteData() : geoIpData();
        };
        Files.write(new File(props.getGeositePath()).toPath(), geoSiteData());
        Files.write(new File(props.getGeoipPath()).toPath(), geoIpData());
        GeoManager manager = manager(props, registry, executor, downloader);
        try {
            assertTrue(manager.updateNow());
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertFalse(manager.updateNow());
            release.countDown();
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    @Test
    public void testUpdateOverwritesExistingFilesAndRecordsMeta() throws Exception {
        ConfigProperties props = props();
        byte[] oldSite = oldGeoSiteData();
        byte[] oldIp = oldGeoIpData();
        byte[] newSite = geoSiteData();
        byte[] newIp = geoIpData();
        Files.write(new File(props.getGeositePath()).toPath(), oldSite);
        Files.write(new File(props.getGeoipPath()).toPath(), oldIp);
        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        GeoDownloader downloader = (url, maxBytes) -> url.endsWith("geosite.dat") ? newSite : newIp;
        GeoManager manager = manager(props, registry, executor, downloader);
        try {
            manager.initialize();
            assertTrue(manager.updateNow());
            waitUntilIdle(manager);

            assertArrayEquals(newSite, Files.readAllBytes(new File(props.getGeositePath()).toPath()));
            assertArrayEquals(newIp, Files.readAllBytes(new File(props.getGeoipPath()).toPath()));

            File metaFile = new File(new File(props.getGeoipPath()).getParentFile(), "geo-meta.properties");
            assertTrue(metaFile.exists());
            Properties meta = new Properties();
            try (InputStream in = Files.newInputStream(metaFile.toPath())) {
                meta.load(in);
            }
            String ipKey = new File(props.getGeoipPath()).getAbsolutePath();
            String siteKey = new File(props.getGeositePath()).getAbsolutePath();
            assertNotNull(meta.getProperty(ipKey + ".downloadedAt"));
            assertNotNull(meta.getProperty(ipKey + ".sha256"));
            assertNotNull(meta.getProperty(siteKey + ".downloadedAt"));
            assertNotNull(meta.getProperty(siteKey + ".sha256"));

            GeoStatus status = manager.status();
            assertTrue(status.getGeoip().isExists());
            assertEquals(newIp.length, status.getGeoip().getSize());
            assertEquals(meta.getProperty(ipKey + ".sha256"), status.getGeoip().getSha256());
            assertTrue(status.getGeoip().getDownloadedAtMillis() > 0);
            assertTrue(status.getGeosite().isExists());
            assertEquals(newSite.length, status.getGeosite().getSize());
            assertEquals(meta.getProperty(siteKey + ".sha256"), status.getGeosite().getSha256());
            assertTrue(status.getGeosite().getDownloadedAtMillis() > 0);
            assertTrue(registry.current().getGeoData().matchSite("cn", "www.baidu.com"));
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    @Test
    public void testSecondFileReplaceFailureRestoresFirstFile() throws Exception {
        ConfigProperties props = props();
        byte[] oldIp = oldGeoIpData();
        Files.write(new File(props.getGeoipPath()).toPath(), oldIp);
        // 让第二个目标（geosite）是一个非空目录，使移动/覆盖必定失败，从而触发事务回滚
        File siteDir = new File(props.getGeositePath());
        assertTrue(siteDir.mkdirs());
        Files.write(new File(siteDir, "blocker").toPath(), new byte[]{1});

        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        GeoDownloader downloader = (url, maxBytes) -> url.endsWith("geosite.dat") ? geoSiteData() : geoIpData();
        GeoManager manager = manager(props, registry, executor, downloader);
        try {
            manager.initialize();
            assertTrue(manager.updateNow());
            waitUntilIdle(manager);

            // 第一个文件必须是旧内容（要么还没被移动，要么已从事务备份恢复）
            assertEquals(oldIp.length, manager.status().getGeoip().getSize());
            assertArrayEquals(oldIp, Files.readAllBytes(new File(props.getGeoipPath()).toPath()));
            assertNotNull(manager.status().getLastError());
            // 两个文件没有同时替换成功，元数据不应被写入
            assertFalse(new File(new File(props.getGeoipPath()).getParentFile(), "geo-meta.properties").exists());
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    @Test
    public void testRelativePathsResolveToDataDirAndLegacyMetaStillReadable() throws Exception {
        ConfigProperties props = new ConfigProperties();
        props.setGeoipPath("./geoip.dat");
        props.setGeositePath("./geosite.dat");
        props.setGeoipUrl("https://example.test/geoip.dat");
        props.setGeositeUrl("https://example.test/geosite.dat");
        props.setGeoUpdateIntervalHours(0);
        props.setGeoDownloadTimeoutMillis(2000);

        File data = tempFolder.newFolder("data");
        Files.write(new File(data, "geoip.dat").toPath(), geoIpData());
        Files.write(new File(data, "geosite.dat").toPath(), geoSiteData());
        Properties oldMeta = new Properties();
        oldMeta.setProperty("C:\\old-root\\.\\geoip.dat.downloadedAt", "123");
        oldMeta.setProperty("C:\\old-root\\.\\geoip.dat.sha256", "abc123");
        try (java.io.OutputStream out = Files.newOutputStream(new File(data, "geo-meta.properties").toPath())) {
            oldMeta.store(out, "old layout");
        }

        RoutingRegistry registry = registryWithGeoRules();
        ConfigExecutor executor = new ConfigExecutor();
        GeoDownloader downloader = (url, maxBytes) -> {
            throw new IOException("不应触发下载");
        };
        GeoManager manager = manager(props, data.getAbsolutePath(), registry, executor, downloader);
        try {
            manager.initialize();
            GeoStatus status = manager.status();
            assertEquals("./geoip.dat", status.getGeoip().getPath());
            assertEquals(123L, status.getGeoip().getDownloadedAtMillis());
            assertEquals("abc123", status.getGeoip().getSha256());
        } finally {
            manager.close();
            executor.destroy();
        }
    }

    private GeoManager manager(ConfigProperties props, RoutingRegistry registry,
                               ConfigExecutor executor, GeoDownloader downloader) throws Exception {
        return manager(props, tempFolder.getRoot().getAbsolutePath(), registry, executor, downloader);
    }

    private GeoManager manager(ConfigProperties props, String dataDir, RoutingRegistry registry,
                               ConfigExecutor executor, GeoDownloader downloader) {
        File base = new File(dataDir);
        return new GeoManager(props, new DataPaths(props, dataDir), registry, executor, downloader,
                new GeoDownloadSettingsStore(new File(base, "geo-settings.yml").toPath()),
                new GeoHistoryStore(new File(base, "geo-history.jsonl").toPath()));
    }

    private void waitUntilIdle(GeoManager manager) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        while (manager.status().isUpdateRunning() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        // 初始化触发的下载可能已经完成；再等待一次状态稳定
        Thread.sleep(50);
    }
}