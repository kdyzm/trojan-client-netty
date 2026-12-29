package com.kdyzm.trojan.client.netty.singbox;

import com.kdyzm.trojan.client.netty.geo.GeoDownloadSettings;
import com.kdyzm.trojan.client.netty.geo.GeoDownloadSettingsStore;
import com.kdyzm.trojan.client.netty.geo.GeoDownloader;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.properties.DataPaths;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class SingBoxBinaryManagerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static final Platform WINDOWS = Platform.forOsArch("Windows 10", "amd64");

    @Test
    public void testDataPathsExposeCoreLocations() {
        DataPaths paths = new DataPaths(new ConfigProperties(), tempFolder.getRoot().getAbsolutePath());
        Path dataDir = paths.dataDir();
        assertEquals(dataDir.resolve("core"), paths.coreDir());
        assertEquals(dataDir.resolve("core-settings.yml"), paths.coreSettingsFile());
    }

    @Test
    public void testManualPathTakesPriorityOverCoreBinary() throws Exception {
        DataPaths paths = dataPaths();
        CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
        Path manual = tempFolder.newFile("manual-sing-box.exe").toPath();
        Files.write(manual, "manual".getBytes(StandardCharsets.UTF_8));
        manual.toFile().setExecutable(true);
        settings.saveBinaryPath(manual.toString());

        Platform current = Platform.detect();
        Path coreBinary = paths.coreDir().resolve(current.id()).resolve(current.binaryName());
        writeExecutable(coreBinary, "core");

        FakeDownloader downloader = new FakeDownloader(new byte[0]);
        SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore(paths), downloader,
                current, "unused");

        assertEquals(manual.toAbsolutePath().normalize(), manager.resolve());
        assertEquals(manual.toAbsolutePath().normalize(), manager.ensureAvailable());
        assertEquals(0, downloader.calls);
    }

    @Test
    public void testCoreBinaryResolvedWhenNoManualPath() throws Exception {
        DataPaths paths = dataPaths();
        CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
        Platform current = Platform.detect();
        Path coreBinary = paths.coreDir().resolve(current.id()).resolve(current.binaryName());
        writeExecutable(coreBinary, "core-binary");

        FakeDownloader downloader = new FakeDownloader(new byte[0]);
        SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore(paths), downloader);

        assertEquals(coreBinary.toAbsolutePath().normalize(), manager.resolve());
        assertEquals(coreBinary.toAbsolutePath().normalize(), manager.ensureAvailable());
        assertEquals(0, downloader.calls);
    }

    @Test
    public void testMissingManualPathFallsBackToCoreOrNull() throws Exception {
        DataPaths paths = dataPaths();
        CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
        settings.saveBinaryPath(paths.dataDir().resolve("does-not-exist").resolve("sing-box").toString());
        FakeDownloader downloader = new FakeDownloader(new byte[0]);
        Platform current = Platform.detect();
        SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore(paths), downloader,
                current, "unused");

        assertNull(manager.resolve());
        assertNull(manager.version());

        Path coreBinary = paths.coreDir().resolve(current.id()).resolve(current.binaryName());
        writeExecutable(coreBinary, "core-binary");
        assertEquals(coreBinary.toAbsolutePath().normalize(), manager.resolve());
    }

    @Test
    public void testNonExecutableManualPathIgnored() throws Exception {
        Path manual = tempFolder.newFile("not-executable").toPath();
        Files.write(manual, "binary".getBytes(StandardCharsets.UTF_8));
        manual.toFile().setExecutable(false);
        // 某些文件系统（如 Windows）会忽略执行位，此时跳过该断言场景
        if (Files.isExecutable(manual)) {
            return;
        }
        DataPaths paths = dataPaths();
        CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
        settings.saveBinaryPath(manual.toString());
        SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore(paths),
                new FakeDownloader(new byte[0]), Platform.detect(), "unused");
        assertNull(manager.resolve());
    }

    @Test
    public void testEnsureAvailableRejectsBadShaAndLeavesNoTargetBinary() throws Exception {
        DataPaths paths = dataPaths();
        CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
        byte[] payload = zipWithBinary("sing-box-1.14.12-windows-amd64", "sing-box.exe", "binary");
        FakeDownloader downloader = new FakeDownloader(payload);
        SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore(paths), downloader,
                WINDOWS, "0000000000000000000000000000000000000000000000000000000000000000");

        try {
            manager.ensureAvailable();
            fail("SHA-256 不匹配时应抛出 IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("SHA-256"));
        }
        assertFalse(Files.exists(paths.coreDir().resolve(WINDOWS.id()).resolve(WINDOWS.binaryName())));
        assertEquals(1, downloader.calls);
        assertCoreDirContainsNoLeftovers(paths);
    }

    @Test
    public void testEnsureAvailableRejectsInvalidArchiveAndLeavesNoTargetBinary() throws Exception {
        DataPaths paths = dataPaths();
        CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
        byte[] payload = "this is not a zip archive".getBytes(StandardCharsets.UTF_8);
        FakeDownloader downloader = new FakeDownloader(payload);
        SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore(paths), downloader,
                WINDOWS, sha256Hex(payload));

        try {
            manager.ensureAvailable();
            fail("无效压缩包应抛出 IOException");
        } catch (IOException expected) {
            // 预期异常
        }
        assertFalse(Files.exists(paths.coreDir().resolve(WINDOWS.id()).resolve(WINDOWS.binaryName())));
        assertCoreDirContainsNoLeftovers(paths);
    }

    @Test
    public void testEnsureAvailableRejectsZipWithoutBinary() throws Exception {
        DataPaths paths = dataPaths();
        CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("sing-box-1.14.12-windows-amd64/LICENSE", "license".getBytes(StandardCharsets.UTF_8));
        byte[] payload = zipEntries(entries);
        FakeDownloader downloader = new FakeDownloader(payload);
        SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore(paths), downloader,
                WINDOWS, sha256Hex(payload));

        try {
            manager.ensureAvailable();
            fail("缺少可执行文件的压缩包应抛出 IOException");
        } catch (IOException expected) {
            // 预期异常
        }
        assertFalse(Files.exists(paths.coreDir().resolve(WINDOWS.id()).resolve(WINDOWS.binaryName())));
        assertCoreDirContainsNoLeftovers(paths);
    }

    @Test
    public void testEnsureAvailablePropagatesDownloadFailure() throws Exception {
        DataPaths paths = dataPaths();
        CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
        GeoDownloader failing = new GeoDownloader() {
            @Override
            public byte[] download(String url, int maxBytes) throws IOException {
                throw new IOException("network down");
            }
        };
        SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore(paths), failing,
                WINDOWS, "0000000000000000000000000000000000000000000000000000000000000000");
        try {
            manager.ensureAvailable();
            fail("下载失败应抛出 IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("network down"));
        }
        assertFalse(Files.exists(paths.coreDir()));
    }

    @Test
    public void testEnsureAvailableDownloadsVerifiesAndInstalls() throws Exception {
        DataPaths paths = dataPaths();
        CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
        GeoDownloadSettingsStore geoStore = geoStore(paths);
        GeoDownloadSettings custom = new GeoDownloadSettings(GeoDownloadSettings.Mode.CUSTOM_HTTP,
                "http://127.0.0.1:7890", "alice", "secret");
        geoStore.save(custom);

        byte[] binaryContent = "sing-box-fake-binary".getBytes(StandardCharsets.UTF_8);
        byte[] payload = zipWithBinary("sing-box-1.14.12-windows-amd64", "sing-box.exe",
                new String(binaryContent, StandardCharsets.UTF_8));
        FakeDownloader downloader = new FakeDownloader(payload);
        SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore, downloader,
                WINDOWS, sha256Hex(payload));

        Path installed = manager.ensureAvailable();

        Path expected = paths.coreDir().resolve("windows-amd64").resolve("sing-box.exe");
        assertEquals(expected, installed);
        assertTrue(Files.isRegularFile(installed));
        assertArrayEquals(binaryContent, Files.readAllBytes(installed));
        assertTrue(Files.isExecutable(installed));
        assertEquals(SingBoxRelease.downloadUrl(WINDOWS), downloader.lastUrl);
        assertEquals(SingBoxBinaryManager.MAX_BINARY_BYTES, downloader.lastMaxBytes);
        assertEquals(80 * 1024 * 1024, SingBoxBinaryManager.MAX_BINARY_BYTES);
        assertSame(custom, downloader.lastSettings);
        assertEquals(1, downloader.calls);

        // 已安装后再次 ensureAvailable 直接返回，不再重复下载
        assertEquals(installed, manager.ensureAvailable());
        assertEquals(1, downloader.calls);

        // 临时下载/解压目录已清理，core 下只保留平台目录
        List<Path> coreEntries;
        try (Stream<Path> entries = Files.list(paths.coreDir())) {
            coreEntries = entries.collect(Collectors.toList());
        }
        assertEquals(1, coreEntries.size());
        assertEquals(paths.coreDir().resolve("windows-amd64"), coreEntries.get(0));
        List<Path> platformEntries;
        try (Stream<Path> entries = Files.list(paths.coreDir().resolve("windows-amd64"))) {
            platformEntries = entries.collect(Collectors.toList());
        }
        assertEquals(1, platformEntries.size());
        assertEquals(expected, platformEntries.get(0));
    }

    @Test
    public void testUnsupportedPlatformDeferredErrorFromInjectedNone() throws Exception {
        DataPaths paths = dataPaths();
        CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
        FakeDownloader downloader = new FakeDownloader(new byte[0]);
        SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore(paths), downloader,
                null, null);

        assertNull(manager.resolve());
        assertNull(manager.version());
        try {
            manager.ensureAvailable();
            fail("不支持的平台应在下载前抛出 IOException");
        } catch (IOException expected) {
            assertTrue("错误信息应说明平台不支持，实际: " + expected.getMessage(),
                    expected.getMessage().contains("不支持") || expected.getMessage().contains("平台"));
        }
        assertEquals("不支持平台时不应触发下载", 0, downloader.calls);
    }

    @Test
    public void testPublicConstructorSurvivesUnsupportedPlatformUntilEnsureAvailable() throws Exception {
        String originalOs = System.getProperty("os.name");
        String originalArch = System.getProperty("os.arch");
        try {
            System.setProperty("os.name", "Plan9");
            System.setProperty("os.arch", "mips");
            DataPaths paths = dataPaths();
            CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
            FakeDownloader downloader = new FakeDownloader(new byte[0]);

            // 构造器不应触发 Platform.detect() 失败，保证仅使用原生 Trojan 时启动正常
            SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore(paths),
                    downloader);
            assertNull(manager.resolve());
            assertNull(manager.version());
            try {
                manager.ensureAvailable();
                fail("不支持的平台应在 ensureAvailable 时抛出 IOException");
            } catch (IOException expected) {
                assertTrue("错误信息应说明平台不支持，实际: " + expected.getMessage(),
                        expected.getMessage().contains("不支持") || expected.getMessage().contains("平台"));
            }
            assertEquals(0, downloader.calls);
        } finally {
            restoreProperty("os.name", originalOs);
            restoreProperty("os.arch", originalArch);
        }
    }

    private static void restoreProperty(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    @Test
    public void testVersionReturnsNullWhenNoBinary() throws Exception {
        DataPaths paths = dataPaths();
        CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
        SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore(paths),
                new FakeDownloader(new byte[0]));
        assertNull(manager.resolve());
        assertNull(manager.version());
    }

    @Test
    public void testVersionReturnsNullForInvalidBinary() throws Exception {
        DataPaths paths = dataPaths();
        CoreSettingsStore settings = new CoreSettingsStore(paths.coreSettingsFile());
        Path invalid = tempFolder.newFile("not-a-binary").toPath();
        Files.write(invalid, "plain text is not executable binary".getBytes(StandardCharsets.UTF_8));
        invalid.toFile().setExecutable(true);
        settings.saveBinaryPath(invalid.toString());
        SingBoxBinaryManager manager = new SingBoxBinaryManager(paths, settings, geoStore(paths),
                new FakeDownloader(new byte[0]));

        assertEquals(invalid.toAbsolutePath().normalize(), manager.resolve());
        assertNull(manager.version());
    }

    @Test
    public void testCoreSettingsStoreRoundTripAndClearing() throws Exception {
        Path file = tempFolder.getRoot().toPath().resolve("nested").resolve("core-settings.yml");
        CoreSettingsStore store = new CoreSettingsStore(file);
        assertNull(store.binaryPath());

        String path = tempFolder.getRoot().toPath().resolve("bin").resolve("sing-box.exe").toString();
        store.saveBinaryPath(path);

        assertTrue(Files.isRegularFile(file));
        String yaml = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        assertTrue(yaml.contains("binaryPath:"));
        assertEquals(path, store.binaryPath());
        assertEquals(path, new CoreSettingsStore(file).binaryPath());

        store.saveBinaryPath("   ");
        assertNull(store.binaryPath());
        assertNull(new CoreSettingsStore(file).binaryPath());
    }

    @Test
    public void testCoreSettingsStoreCorruptFileFallsBackToNull() throws Exception {
        Path file = tempFolder.newFile("core-settings.yml").toPath();
        Files.write(file, "binaryPath: [unterminated".getBytes(StandardCharsets.UTF_8));
        assertNull(new CoreSettingsStore(file).binaryPath());

        Files.write(file, "just-a-plain-string".getBytes(StandardCharsets.UTF_8));
        assertNull(new CoreSettingsStore(file).binaryPath());

        Files.write(file, new byte[0]);
        assertNull(new CoreSettingsStore(file).binaryPath());
    }

    private DataPaths dataPaths() {
        return new DataPaths(new ConfigProperties(), tempFolder.getRoot().toPath().resolve("data").toString());
    }

    private static GeoDownloadSettingsStore geoStore(DataPaths paths) {
        return new GeoDownloadSettingsStore(paths.geoSettingsFile());
    }

    private static void writeExecutable(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        file.toFile().setExecutable(true);
    }

    private static byte[] zipWithBinary(String platformDir, String binaryName, String content) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put(platformDir + "/" + binaryName, content.getBytes(StandardCharsets.UTF_8));
        entries.put(platformDir + "/LICENSE", "license".getBytes(StandardCharsets.UTF_8));
        return zipEntries(entries);
    }

    private static byte[] zipEntries(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static void assertCoreDirContainsNoLeftovers(DataPaths paths) throws IOException {
        if (!Files.exists(paths.coreDir())) {
            return;
        }
        List<Path> leftovers = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(paths.coreDir())) {
            stream.filter(path -> !path.equals(paths.coreDir())).forEach(leftovers::add);
        }
        assertTrue("core 目录不应残留临时或目标文件: " + leftovers, leftovers.isEmpty());
    }

    private static final class FakeDownloader implements GeoDownloader {
        final byte[] payload;
        int calls;
        String lastUrl;
        int lastMaxBytes;
        GeoDownloadSettings lastSettings;

        FakeDownloader(byte[] payload) {
            this.payload = payload;
        }

        @Override
        public byte[] download(String url, int maxBytes) throws IOException {
            return download(url, maxBytes, null);
        }

        @Override
        public byte[] download(String url, int maxBytes, GeoDownloadSettings settings) throws IOException {
            calls++;
            lastUrl = url;
            lastMaxBytes = maxBytes;
            lastSettings = settings;
            return payload;
        }
    }
}
