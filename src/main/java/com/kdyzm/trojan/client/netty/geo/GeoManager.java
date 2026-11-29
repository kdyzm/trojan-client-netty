package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.geo.cron.CronExpression;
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
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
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
    private final GeoDownloadSettingsStore settingsStore;
    private final GeoHistoryStore historyStore;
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
    private final Object scheduleLock = new Object();
    private volatile GeoUpdateSchedule schedule = new GeoUpdateSchedule(false, GeoUpdateSchedule.DEFAULT_CRON);
    private ScheduledFuture<?> scheduledFuture;
    private volatile long nextRunMillis;

    public GeoManager(ConfigProperties properties, DataPaths dataPaths, RoutingRegistry registry,
                      ConfigExecutor configExecutor, GeoDownloader downloader,
                      GeoDownloadSettingsStore settingsStore, GeoHistoryStore historyStore) {
        this.properties = properties;
        this.dataPaths = dataPaths;
        this.registry = registry;
        this.configExecutor = configExecutor;
        this.downloader = downloader;
        this.settingsStore = settingsStore;
        this.historyStore = historyStore;
    }

    /**
     * 加载本地数据与定时配置；真正的首发/补检/排期见 {@link #startScheduler()}，
     * 必须由启动入口在代理端口 bind 完成后调用。
     */
    public void initialize() {
        loadMeta();
        lastSuccessMillis = lastSuccessFromMeta();
        GeoData initial = loadFromDisk();
        registry.rebuildGeo(initial);
        try {
            schedule = settingsStore.scheduleOr(properties.getGeoUpdateIntervalHours());
        } catch (RuntimeException e) {
            //配置里的 intervalHours 或文件内容异常时不能拖垮启动，退回关闭自动更新
            log.warn("初始化定时更新配置失败，已关闭自动更新: {}", e.getMessage());
            schedule = new GeoUpdateSchedule(false, GeoUpdateSchedule.DEFAULT_CRON);
        }
    }

    /**
     * 端口就绪后调用：dat 缺失或已错过计划时补一次下载，然后按 cron 排下一次。
     * 延迟到 bind 之后，保证“本地 HTTP 代理”模式首次下载时本机代理已经可用。
     */
    public void startScheduler() {
        GeoUpdateSchedule current = schedule;
        boolean missing = !Files.exists(dataPaths.geoipFile())
                || !Files.exists(dataPaths.geositeFile());
        if (missing) {
            updateNow(GeoUpdateRecord.TRIGGER_STARTUP);
        } else if (current.isEnabled() && isMissed(current)) {
            log.info("检测到已错过的定时更新，启动后补一次");
            updateNow(GeoUpdateRecord.TRIGGER_STARTUP);
        }
        applySchedule(current);
    }

    /**
     * 上次成功下载时间之后应该有一次触发，但触发时刻已经过去 → 视为错过。
     * 没有下载时间（无 geo-meta 的旧部署）时不做补检，避免每次启动都下载。
     */
    private boolean isMissed(GeoUpdateSchedule current) {
        long lastSuccess = lastSuccessFromMeta();
        if (lastSuccess <= 0 || lastSuccess > System.currentTimeMillis()) {
            return false;
        }
        try {
            Date next = current.nextAfter(new Date(lastSuccess));
            return next.getTime() <= System.currentTimeMillis();
        } catch (RuntimeException e) {
            log.warn("判断是否错过定时更新失败: {}", e.getMessage());
            return false;
        }
    }

    private synchronized void applySchedule(GeoUpdateSchedule current) {
        synchronized (scheduleLock) {
            //触发任务使用的是旧快照：期间被保存/禁用过就不要再排期，避免覆盖新配置
            if (current != null && current != schedule) {
                return;
            }
            if (scheduledFuture != null) {
                scheduledFuture.cancel(false);
                scheduledFuture = null;
            }
            nextRunMillis = 0L;
            if (closed || current == null || !current.isEnabled()) {
                return;
            }
            Date next;
            try {
                next = current.nextAfter(new Date());
            } catch (RuntimeException e) {
                log.warn("Cron 表达式没有未来触发时间: {}（{}）", current.getCron(), e.getMessage());
                return;
            }
            long delay = Math.max(0L, next.getTime() - System.currentTimeMillis());
            scheduledFuture = scheduler.schedule(() -> onScheduleFire(current), delay, TimeUnit.MILLISECONDS);
            nextRunMillis = next.getTime();
        }
    }

    private void onScheduleFire(GeoUpdateSchedule fired) {
        try {
            updateNow(GeoUpdateRecord.TRIGGER_SCHEDULED);
        } catch (RuntimeException e) {
            log.warn("定时更新触发失败: {}", e.getMessage());
        } finally {
            //更新是异步的，这里按 cron 立刻排下一次，不受下载耗时影响；
            //applySchedule 会校验当前计划是否仍是这次触发时的快照
            applySchedule(fired);
        }
    }

    /** 保存新的定时计划并立即重排；关闭时取消已排任务 */
    @Override
    public void saveUpdateSchedule(boolean enabled, String cron) throws IOException {
        GeoUpdateSchedule fresh = settingsStore.saveSchedule(enabled, cron);
        schedule = fresh;
        applySchedule(fresh);
    }

    @Override
    public GeoUpdateSchedule updateSchedule() {
        return schedule;
    }

    @Override
    public long nextRunMillis() {
        return nextRunMillis;
    }

    @Override
    public java.util.List<Long> previewRuns(String cron, int count) {
        CronExpression expression = GeoUpdateSchedule.parse(cron);
        int limit = count <= 0 ? 5 : Math.min(count, 20);
        java.util.List<Long> result = new java.util.ArrayList<>(limit);
        Date cursor = new Date();
        for (int i = 0; i < limit; i++) {
            Date next;
            try {
                next = expression.getNextValidTimeAfter(cursor);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Cron 表达式没有有效的运行时间");
            }
            if (next == null) {
                break;
            }
            cursor = next;
            result.add(cursor.getTime());
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException("Cron 表达式没有有效的运行时间");
        }
        return result;
    }

    /** 两个 dat 中较新的下载时间（用于页面展示“上次成功”）；都没有时返回 0 */
    private long lastSuccessFromMeta() {
        long geoip = metaTime(dataPaths.geoipFile());
        long geosite = metaTime(dataPaths.geositeFile());
        return Math.max(geoip, geosite);
    }

    private long metaTime(Path path) {
        synchronized (meta) {
            String value = metaValue(path, "downloadedAt");
            if (value == null) {
                return 0L;
            }
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException e) {
                return 0L;
            }
        }
    }

    @Override
    public long lastSuccessMillis() {
        long persisted = lastSuccessFromMeta();
        return Math.max(persisted, lastSuccessMillis);
    }

    public boolean updateNow() {
        return updateNow(GeoUpdateRecord.TRIGGER_MANUAL);
    }

    public boolean updateNow(String trigger) {
        if (closed) {
            return false;
        }
        if (!updating.compareAndSet(false, true)) {
            return false;
        }
        final long startedAt = System.currentTimeMillis();
        final GeoDownloadSettings settings = settingsStore.current();
        final String mode = settings.getMode().wireName();
        try {
            downloadExecutor.execute(() -> {
                long geoipSize = 0L;
                long geositeSize = 0L;
                try {
                    //一次更新内使用同一份设置快照，避免两次下载中途切换代理导致历史记录与实际不符
                    byte[] geoipBytes = downloader.download(properties.getGeoipUrl(), MAX_GEO_BYTES, settings);
                    byte[] geositeBytes = downloader.download(properties.getGeositeUrl(), MAX_GEO_BYTES, settings);
                    geoipSize = geoipBytes.length;
                    geositeSize = geositeBytes.length;
                    Map<String, GeoIpEntry> ipEntries = GeoProtoDecoder.decodeGeoIp(geoipBytes);
                    Map<String, java.util.List<GeoDomain>> siteEntries = GeoProtoDecoder.decodeGeoSite(geositeBytes);
                    if (ipEntries.isEmpty() || siteEntries.isEmpty()) {
                        throw new IOException("Geo 数据为空");
                    }
                    byte[] ipSha = sha256(geoipBytes);
                    byte[] siteSha = sha256(geositeBytes);
                    final long finalIpSize = geoipSize;
                    final long finalSiteSize = geositeSize;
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
                    appendHistory(trigger, true, startedAt, finalIpSize, finalSiteSize, mode, null);
                } catch (Exception e) {
                    lastError = e.getMessage();
                    log.warn("Geo 数据更新失败，保留旧文件: {}", e.getMessage());
                    appendHistory(trigger, false, startedAt, geoipSize, geositeSize, mode, e.getMessage());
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

    @Override
    public GeoDownloadSettings downloadSettings() {
        return settingsStore.current();
    }

    @Override
    public void saveDownloadSettings(String mode, String proxyUrl, String username,
                                     String password, boolean clearPassword) throws IOException {
        settingsStore.saveFromApi(mode, proxyUrl, username, password, clearPassword);
    }

    @Override
    public java.util.List<GeoUpdateRecord> updateHistory(int limit) {
        return historyStore.recent(limit);
    }

    @Override
    public String localProxyUrl() {
        Integer port = properties.getHttpPort();
        return port == null ? null : "http://127.0.0.1:" + port;
    }

    /**
     * 历史记录属于旁路信息，写入失败不能影响下载结果，也不能让异常逃出定时任务
     * （ScheduledExecutorService 一旦收到异常会取消后续所有执行）。
     */
    private void appendHistory(String trigger, boolean success, long startedAt,
                               long geoipSize, long geositeSize, String mode, String error) {
        try {
            historyStore.append(new GeoUpdateRecord(System.currentTimeMillis(), trigger, success,
                    System.currentTimeMillis() - startedAt, geoipSize, geositeSize, mode, error));
        } catch (RuntimeException e) {
            log.warn("写入 Geo 更新历史失败: {}", e.getMessage());
        }
    }

    public GeoStatus status() {
        RoutingTable current = registry.current();
        Set<String> missingIps = new LinkedHashSet<>(current.referencedGeoIpCodes());
        missingIps.removeAll(current.getGeoData().ipCodes());
        Set<String> missingSites = new LinkedHashSet<>(current.referencedGeoSiteCodes());
        missingSites.removeAll(current.getGeoData().siteCodes());
        return new GeoStatus(updating.get(), lastError, lastSuccessMillis(),
                fileStatus(properties.getGeoipPath(), dataPaths.geoipFile(), properties.getGeoipUrl()),
                fileStatus(properties.getGeositePath(), dataPaths.geositeFile(), properties.getGeositeUrl()),
                Collections.unmodifiableSet(missingIps), Collections.unmodifiableSet(missingSites));
    }

    @Override
    public void close() {
        closed = true;
        synchronized (scheduleLock) {
            if (scheduledFuture != null) {
                scheduledFuture.cancel(false);
                scheduledFuture = null;
            }
            nextRunMillis = 0L;
        }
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
        return new GeoFileStatus(displayPath, path.toAbsolutePath().toString(), url, exists,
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