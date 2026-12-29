package com.kdyzm.trojan.client.netty.singbox;

import com.kdyzm.trojan.client.netty.geo.GeoDownloadSettings;
import com.kdyzm.trojan.client.netty.geo.GeoDownloadSettingsStore;
import com.kdyzm.trojan.client.netty.geo.GeoDownloader;
import com.kdyzm.trojan.client.netty.properties.DataPaths;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * sing-box 二进制管理：按平台查找、下载安装与版本读取。
 * 查找顺序：手动路径（core-settings.yml）→ data/core/&lt;platform&gt;/&lt;binary&gt; → 自动下载固定 release 并校验 SHA-256。
 * 下载复用 geo 下载代理设置（GeoDownloadSettingsStore）；ensureAvailable 为同步方法，由上层在任务执行器线程调用。
 */
@Slf4j
public class SingBoxBinaryManager {

    /** 下载 sing-box 发行包的大小上限（80MB） */
    public static final int MAX_BINARY_BYTES = 80 * 1024 * 1024;

    private static final long VERSION_TIMEOUT_SECONDS = 5L;

    private final DataPaths dataPaths;
    private final CoreSettingsStore settingsStore;
    private final GeoDownloadSettingsStore geoDownloadSettingsStore;
    private final GeoDownloader downloader;
    private final Object platformLock = new Object();
    private volatile Platform platform;
    private volatile String platformError;
    private volatile boolean platformResolved;
    private volatile String expectedSha256;

    /**
     * 构造器不调用 Platform.detect()：不支持的 OS/CPU 架构不会阻止仅使用原生 Trojan 的 Spring 启动，
     * 平台识别失败延迟到首次 resolve/ensureAvailable 时暴露。
     */
    public SingBoxBinaryManager(DataPaths dataPaths, CoreSettingsStore settingsStore,
                                GeoDownloadSettingsStore geoDownloadSettingsStore, GeoDownloader downloader) {
        this(dataPaths, settingsStore, geoDownloadSettingsStore, downloader, null, null, false);
    }

    /**
     * 测试用：注入平台与期望 SHA-256，避免依赖真实平台与网络；
     * platform 为 null 表示当前平台不受支持（用于验证延迟报错）。
     */
    SingBoxBinaryManager(DataPaths dataPaths, CoreSettingsStore settingsStore,
                         GeoDownloadSettingsStore geoDownloadSettingsStore, GeoDownloader downloader,
                         Platform platform, String expectedSha256) {
        this(dataPaths, settingsStore, geoDownloadSettingsStore, downloader, platform, expectedSha256, true);
    }

    private SingBoxBinaryManager(DataPaths dataPaths, CoreSettingsStore settingsStore,
                                 GeoDownloadSettingsStore geoDownloadSettingsStore, GeoDownloader downloader,
                                 Platform platform, String expectedSha256, boolean platformPreset) {
        if (dataPaths == null) {
            throw new IllegalArgumentException("数据目录不能为空");
        }
        this.dataPaths = dataPaths;
        this.settingsStore = settingsStore;
        this.geoDownloadSettingsStore = geoDownloadSettingsStore;
        this.downloader = downloader;
        if (platformPreset) {
            this.platform = platform;
            this.platformError = platform == null
                    ? "当前操作系统或 CPU 架构不受支持，无法使用 sing-box 内核" : null;
            this.expectedSha256 = expectedSha256 == null ? null : expectedSha256.trim();
            this.platformResolved = true;
        } else {
            this.platform = null;
            this.platformError = null;
            this.expectedSha256 = null;
            this.platformResolved = false;
        }
    }

    /**
     * 解析可用的 sing-box 二进制路径：优先手动路径，其次 data/core/&lt;platform&gt;/&lt;binary&gt;；都不存在返回 null。
     */
    public Path resolve() {
        Path manual = resolveManual();
        if (manual != null) {
            return manual;
        }
        Path bundled = bundledBinary();
        if (bundled != null) {
            return bundled;
        }
        return null;
    }

    /**
     * 确保 sing-box 内核可用：已有二进制直接返回；否则下载固定 release、校验 SHA-256、解压并安装到
     * data/core/&lt;platform&gt;/，最后设置可执行位。任何失败均抛出 IOException 且不留下目标二进制。
     */
    public Path ensureAvailable() throws IOException {
        Path existing = resolve();
        if (existing != null) {
            return existing;
        }
        Platform resolvedPlatform = resolvePlatform();
        if (resolvedPlatform == null) {
            String reason = platformError == null ? "当前操作系统或 CPU 架构不受支持" : platformError;
            throw new IOException("不支持的 sing-box 平台，无法自动下载内核: " + reason);
        }
        if (downloader == null) {
            throw new IOException("未配置 sing-box 内核下载器");
        }
        String sha256 = expectedSha256;
        if (sha256 == null || sha256.isEmpty()) {
            throw new IOException("缺少 sing-box 内核 SHA-256 校验值，拒绝自动安装");
        }
        String url = SingBoxRelease.downloadUrl(resolvedPlatform);
        log.info("未找到可用的 sing-box 内核，开始下载: {}", url);
        GeoDownloadSettings settings = geoDownloadSettingsStore == null
                ? GeoDownloadSettings.direct() : geoDownloadSettingsStore.current();
        byte[] payload = downloader.download(url, MAX_BINARY_BYTES, settings);
        if (payload == null || payload.length == 0) {
            throw new IOException("下载 sing-box 内核失败：返回内容为空");
        }

        Path coreDir = dataPaths.coreDir();
        Files.createDirectories(coreDir);
        Path tempDir = Files.createTempDirectory(coreDir, ".download-");
        try {
            Path archive = tempDir.resolve(resolvedPlatform.assetName(SingBoxRelease.VERSION));
            Files.write(archive, payload);
            String actualSha256 = sha256Hex(payload);
            if (!sha256.equalsIgnoreCase(actualSha256)) {
                throw new IOException("sing-box 内核 SHA-256 校验失败（期望 " + sha256
                        + "，实际 " + actualSha256 + "）");
            }

            Path extractDir = tempDir.resolve("extract");
            Files.createDirectories(extractDir);
            Path extractedBinary = ArchiveExtractor.extract(archive, extractDir);

            Path targetDir = platformDir(resolvedPlatform);
            Files.createDirectories(targetDir);
            Path target = targetDir.resolve(resolvedPlatform.binaryName());
            Files.move(extractedBinary, target, StandardCopyOption.REPLACE_EXISTING);
            target.toFile().setExecutable(true);
            if (!Files.isExecutable(target)) {
                Files.deleteIfExists(target);
                throw new IOException("设置 sing-box 可执行权限失败: " + target);
            }
            log.info("sing-box 内核已安装: {}", target);
            return target;
        } finally {
            deleteRecursivelyQuietly(tempDir);
        }
    }

    /**
     * 执行 `<binary> version` 并返回首行；二进制缺失、执行失败或超时返回 null，不抛异常。
     */
    public String version() {
        Path binary = resolve();
        if (binary == null) {
            return null;
        }
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(binary.toString(), "version");
            builder.redirectErrorStream(true);
            process = builder.start();
            if (!process.waitFor(VERSION_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                return null;
            }
            if (process.exitValue() != 0) {
                return null;
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String firstLine = reader.readLine();
                if (firstLine == null) {
                    return null;
                }
                String trimmed = firstLine.trim();
                return trimmed.isEmpty() ? null : trimmed;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            log.debug("读取 sing-box 版本失败: {}", e.getMessage());
            return null;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private Path resolveManual() {
        if (settingsStore == null) {
            return null;
        }
        String configured = settingsStore.binaryPath();
        if (configured == null || configured.trim().isEmpty()) {
            return null;
        }
        Path path;
        try {
            path = dataPaths.resolve(configured);
        } catch (RuntimeException e) {
            log.warn("手动指定的 sing-box 路径非法，已忽略: {}", e.getMessage());
            return null;
        }
        if (Files.isRegularFile(path) && Files.isExecutable(path)) {
            return path;
        }
        log.debug("手动指定的 sing-box 文件不可用（不存在或不可执行），已忽略: {}", path);
        return null;
    }

    private Path bundledBinary() {
        Platform resolvedPlatform = resolvePlatform();
        if (resolvedPlatform == null) {
            return null;
        }
        Path path = platformDir(resolvedPlatform).resolve(resolvedPlatform.binaryName());
        if (Files.isRegularFile(path) && Files.isExecutable(path)) {
            return path;
        }
        return null;
    }

    private Platform resolvePlatform() {
        if (platformResolved) {
            return platform;
        }
        synchronized (platformLock) {
            if (!platformResolved) {
                try {
                    Platform detected = Platform.detect();
                    expectedSha256 = SingBoxRelease.sha256(detected);
                    platform = detected;
                    platformError = null;
                } catch (RuntimeException e) {
                    platform = null;
                    String message = e.getMessage();
                    platformError = message == null || message.trim().isEmpty()
                            ? "当前操作系统或 CPU 架构不受支持" : message;
                    log.warn("当前平台不支持 sing-box 内核（原生 Trojan 不受影响）: {}", platformError);
                } finally {
                    platformResolved = true;
                }
            }
            return platform;
        }
    }

    private Path platformDir(Platform targetPlatform) {
        return dataPaths.coreDir().resolve(targetPlatform.id());
    }

    static String sha256Hex(byte[] data) throws IOException {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder builder = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                builder.append(Character.forDigit((b >>> 4) & 0x0f, 16));
                builder.append(Character.forDigit(b & 0x0f, 16));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("当前 JVM 不支持 SHA-256", e);
        }
    }

    private static void deleteRecursivelyQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.debug("清理 sing-box 临时文件失败: {} ({})", path, e.getMessage());
                }
            });
        } catch (IOException e) {
            log.debug("清理 sing-box 临时目录失败: {} ({})", dir, e.getMessage());
        }
    }
}
