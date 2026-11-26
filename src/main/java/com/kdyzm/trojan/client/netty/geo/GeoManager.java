package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.properties.DataPaths;
import com.kdyzm.trojan.client.netty.routing.RoutingTable;
import com.kdyzm.trojan.client.netty.rules.ConfigExecutor;
import com.kdyzm.trojan.client.netty.rules.RoutingRegistry;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
public class GeoManager implements GeoAdmin, AutoCloseable {

    private static final int MAX_GEO_BYTES = 100 * 1024 * 1024;
    private static final String META_FILE = "geo-meta.properties";
    private static final long APPLY_TIMEOUT_MILLIS = 120000L;

    private final ConfigProperties properties;
    private final DataPaths dataPaths;
    private final RoutingRegistry registry;
    private final ConfigExecutor configExecutor;
    private final GeoDownloader downloader;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "geo-scheduler");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService downloadExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "geo-downloader");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean updating = new AtomicBoolean(false);
    /**
     * 串行化“替换文件 + 发布 + 写元数据”这一整段，避免 updating 被超时清理后出现第二次并发 apply。
     */
    private final Object applyLock = new Object();

    private volatile String lastError;
    private volatile long lastSuccessMillis;
    private volatile boolean closed = false;
    private final Properties meta = new Properties();

    public GeoManager(ConfigProperties properties, DataPaths dataPaths, RoutingRegistry registry,
                      ConfigExecutor configExecutor, GeoDownloader downloader) {
        this.properties = properties;
        this.dataPaths = dataPaths;
        this.registry = registry;
        this.configExecutor = configExecutor;
        this.downloader = downloader;
    }

    public void initialize() {
        loadMeta();
        GeoData initial = loadFromDisk();
        registry.rebuildGeo(initial);
        boolean missing = !Files.exists(dataPaths.geoipFile())
                || !Files.exists(dataPaths.geositeFile());
        if (missing) {
            updateNow();
        }
        if (properties.getGeoUpdateIntervalHours() > 0) {
            scheduler.scheduleWithFixedDelay(this::updateNow,
                    properties.getGeoUpdateIntervalHours(), properties.getGeoUpdateIntervalHours(), TimeUnit.HOURS);
        }
    }

    public boolean updateNow() {
        if (closed) {
            return false;
        }
        if (!updating.compareAndSet(false, true)) {
            return false;
        }
        try {
            downloadExecutor.execute(() -> {
                try {
                    byte[] geoipBytes = downloader.download(properties.getGeoipUrl(), MAX_GEO_BYTES);
                    byte[] geositeBytes = downloader.download(properties.getGeositeUrl(), MAX_GEO_BYTES);
                    Map<String, GeoIpEntry> ipEntries = GeoProtoDecoder.decodeGeoIp(geoipBytes);
                    Map<String, java.util.List<GeoDomain>> siteEntries = GeoProtoDecoder.decodeGeoSite(geositeBytes);
                    if (ipEntries.isEmpty() || siteEntries.isEmpty()) {
                        throw new IOException("Geo 数据为空");
                    }
                    byte[] ipSha = sha256(geoipBytes);
                    byte[] siteSha = sha256(geositeBytes);
                    configExecutor.submitAndWait(() -> {
                        synchronized (applyLock) {
                            replaceGeoFiles(geoipBytes, geositeBytes);
                            registry.rebuildGeo(new GeoData(siteEntries, ipEntries));
                            recordMeta(dataPaths.geoipFile().toString(), geoipBytes, byteArrayToHex(ipSha));
                            recordMeta(dataPaths.geositeFile().toString(), geositeBytes, byteArrayToHex(siteSha));
                            lastError = null;
                            lastSuccessMillis = System.currentTimeMillis();
                        }
                        return null;
                    }, APPLY_TIMEOUT_MILLIS);
                    log.info("Geo 数据更新完成");
                } catch (Exception e) {
                    lastError = e.getMessage();
                    log.warn("Geo 数据更新失败，保留旧文件: {}", e.getMessage());
                } finally {
                    updating.set(false);
                }
            });
        } catch (RejectedExecutionException e) {
            updating.set(false);
            log.warn("Geo 下载线程池已关闭，忽略本次更新");
            return false;
        }
        return true;
    }

    public GeoStatus status() {
        RoutingTable current = registry.current();
        Set<String> missingIps = new LinkedHashSet<>(current.referencedGeoIpCodes());
        missingIps.removeAll(current.getGeoData().ipCodes());
        Set<String> missingSites = new LinkedHashSet<>(current.referencedGeoSiteCodes());
        missingSites.removeAll(current.getGeoData().siteCodes());
        return new GeoStatus(updating.get(), lastError, lastSuccessMillis,
                fileStatus(properties.getGeoipPath(), dataPaths.geoipFile(), properties.getGeoipUrl()),
                fileStatus(properties.getGeositePath(), dataPaths.geositeFile(), properties.getGeositeUrl()),
                Collections.unmodifiableSet(missingIps), Collections.unmodifiableSet(missingSites));
    }

    @Override
    public void close() {
        closed = true;
        scheduler.shutdownNow();
        downloadExecutor.shutdownNow();
    }

    private GeoData loadFromDisk() {
        Map<String, GeoIpEntry> ips = Collections.emptyMap();
        Map<String, java.util.List<GeoDomain>> sites = Collections.emptyMap();
        try {
            Path ipFile = dataPaths.geoipFile();
            if (Files.exists(ipFile)) {
                ips = GeoProtoDecoder.decodeGeoIp(Files.readAllBytes(ipFile));
            }
            Path siteFile = dataPaths.geositeFile();
            if (Files.exists(siteFile)) {
                sites = GeoProtoDecoder.decodeGeoSite(Files.readAllBytes(siteFile));
            }
        } catch (Exception e) {
            lastError = "加载本地 Geo 文件失败: " + e.getMessage();
            log.warn(lastError);
        }
        return new GeoData(sites, ips);
    }

    private GeoFileStatus fileStatus(String displayPath, Path path, String url) {
        boolean exists = Files.exists(path);
        long downloadedAt = 0L;
        String sha = null;
        synchronized (meta) {
            String at = metaValue(path, "downloadedAt");
            if (at != null) {
                try {
                    downloadedAt = Long.parseLong(at);
                } catch (NumberFormatException ignored) {
                    downloadedAt = 0L;
                }
            }
            sha = metaValue(path, "sha256");
        }
        return new GeoFileStatus(displayPath, url, exists,
                exists ? path.toFile().length() : 0L, downloadedAt, sha);
    }

    /**
     * 优先按新绝对路径键读取；找不到时按文件名后缀兼容旧绝对路径键，
     * 避免数据目录迁移后导致下载时间/SHA-256 显示丢失。
     */
    private String metaValue(Path path, String field) {
        String key = path.toAbsolutePath() + "." + field;
        String value = meta.getProperty(key);
        if (value != null) {
            return value;
        }
        String suffix = path.getFileName() + "." + field;
        for (String propertyName : meta.stringPropertyNames()) {
            if (propertyName.endsWith("/" + suffix) || propertyName.endsWith("\\" + suffix)) {
                return meta.getProperty(propertyName);
            }
        }
        return null;
    }

    /**
     * 事务性地替换两个 Geo 文件：先把两个新文件写入同目录临时文件、把两个旧目标复制为同目录备份，
     * 再依次移动到位；任一步失败都把两个目标恢复成更新前的状态（原来不存在的目标删除掉），
     * 最后清理临时/备份文件并抛出原始异常。只有这里成功返回，调用方才会发布内存数据并写元数据。
     */
    private void replaceGeoFiles(byte[] geoipBytes, byte[] geositeBytes) throws IOException {
        Path geoipTarget = dataPaths.geoipFile().toAbsolutePath();
        Path geositeTarget = dataPaths.geositeFile().toAbsolutePath();
        boolean geoipExisted = Files.exists(geoipTarget);
        boolean geositeExisted = Files.exists(geositeTarget);
        Path geoipTemp = null;
        Path geositeTemp = null;
        Path geoipBackup = null;
        Path geositeBackup = null;
        try {
            geoipTemp = writeTempFile(geoipTarget, geoipBytes);
            geositeTemp = writeTempFile(geositeTarget, geositeBytes);
            if (geoipExisted) {
                geoipBackup = copyBackup(geoipTarget);
            }
            if (geositeExisted) {
                geositeBackup = copyBackup(geositeTarget);
            }
            moveIntoPlace(geoipTemp, geoipTarget);
            geoipTemp = null;
            moveIntoPlace(geositeTemp, geositeTarget);
            geositeTemp = null;
        } catch (IOException e) {
            restoreTarget(geoipTarget, geoipBackup, geoipExisted);
            restoreTarget(geositeTarget, geositeBackup, geositeExisted);
            throw e;
        } finally {
            deleteQuietly(geoipTemp);
            deleteQuietly(geositeTemp);
            deleteQuietly(geoipBackup);
            deleteQuietly(geositeBackup);
        }
    }

    private Path writeTempFile(Path target, byte[] data) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = Files.createTempFile(parent, "geo", ".tmp");
        Files.write(temp, data);
        return temp;
    }

    private Path copyBackup(Path target) throws IOException {
        Path backup = Files.createTempFile(target.getParent(), "geo", ".bak");
        Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
        return backup;
    }

    private void moveIntoPlace(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void restoreTarget(Path target, Path backup, boolean existed) {
        try {
            if (existed && backup != null && Files.exists(backup)) {
                Files.move(backup, target, StandardCopyOption.REPLACE_EXISTING);
            } else if (!existed) {
                Files.deleteIfExists(target);
            }
        } catch (IOException restoreError) {
            log.error("恢复 Geo 文件失败: {}", target, restoreError);
        }
    }

    private void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("清理 Geo 临时/备份文件失败: {}", path);
        }
    }

    private void recordMeta(String path, byte[] data, String sha) throws IOException {
        File metaFile = metaFile();
        synchronized (meta) {
            meta.setProperty(new File(path).getAbsolutePath() + ".downloadedAt",
                    String.valueOf(System.currentTimeMillis()));
            meta.setProperty(new File(path).getAbsolutePath() + ".sha256", sha);
            try (java.io.OutputStream out = Files.newOutputStream(metaFile.toPath())) {
                meta.store(out, "geo meta");
            }
        }
    }

    private void loadMeta() {
        File metaFile = metaFile();
        if (!metaFile.exists()) {
            return;
        }
        synchronized (meta) {
            try (InputStream in = Files.newInputStream(metaFile.toPath())) {
                meta.load(in);
            } catch (IOException e) {
                log.warn("读取 geo-meta.properties 失败: {}", e.getMessage());
            }
        }
    }

    private File metaFile() {
        Path ip = dataPaths.geoipFile().toAbsolutePath();
        Path parent = ip.getParent();
        return parent == null ? new File(META_FILE) : parent.resolve(META_FILE).toFile();
    }

    private static byte[] sha256(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(data);
    }

    private static String byteArrayToHex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }
}