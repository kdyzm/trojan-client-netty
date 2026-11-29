package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.properties.DataPaths;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import javax.annotation.PostConstruct;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Geo 下载设置与定时更新的持久化：data/geo-settings.yml，原子写入，启动时加载。
 * 文件不存在时回落为直连并让调用方按 geo.update.intervalHours 生成默认计划；
 * 文件解析失败时保留上一次成功加载的设置（启动时即默认值），并关闭自动更新，不阻断启动。
 */
@Slf4j
@Component
public class GeoDownloadSettingsStore {

    private final Path file;
    private volatile GeoDownloadSettings settings = GeoDownloadSettings.direct();
    private volatile GeoUpdateSchedule schedule;

    @Autowired
    public GeoDownloadSettingsStore(DataPaths dataPaths) {
        this(dataPaths.geoSettingsFile());
    }

    public GeoDownloadSettingsStore(Path file) {
        this.file = file;
    }

    @PostConstruct
    public void initialize() {
        load();
    }

    public GeoDownloadSettings current() {
        return settings;
    }

    /** 已保存的定时计划；未配置过时返回 null（主要供诊断与测试使用） */
    public GeoUpdateSchedule currentSchedule() {
        return schedule;
    }

    /** 已保存的定时计划；未配置时按旧配置的 intervalHours 生成默认值 */
    public GeoUpdateSchedule scheduleOr(int intervalHours) {
        GeoUpdateSchedule saved = schedule;
        return saved != null ? saved : GeoUpdateSchedule.fromIntervalHours(intervalHours);
    }

    public synchronized void load() {
        schedule = null;
        if (!Files.isRegularFile(file)) {
            settings = GeoDownloadSettings.direct();
            return;
        }
        try {
            String text = quoteScheduleCron(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
            Map<String, Object> values = new Yaml().load(text);
            if (values == null) {
                settings = GeoDownloadSettings.direct();
                return;
            }
            String mode = stringValue(values.get("mode"));
            String url = stringValue(values.get("proxyUrl"));
            String username = stringValue(values.get("proxyUsername"));
            String password = stringValue(values.get("proxyPassword"));
            settings = new GeoDownloadSettings(GeoDownloadSettings.Mode.parse(
                    mode == null || mode.isEmpty() ? "direct" : mode), url, username, password);
            schedule = readSchedule(values);
        } catch (Exception e) {
            //解析失败时保持上一次成功加载的配置，避免把代理设置误重置为直连后又被页面保存落盘；
            //同时关闭自动更新，不能因为文件损坏而回落到 intervalHours 把用户已禁用的计划重新打开
            log.warn("读取 geo-settings.yml 失败，沿用上次成功加载的配置并关闭自动更新: {}", e.getMessage());
            if (schedule == null) {
                schedule = new GeoUpdateSchedule(false, GeoUpdateSchedule.DEFAULT_CRON);
            }
        }
    }

    private static final java.util.regex.Pattern SCHEDULE_CRON_LINE =
            java.util.regex.Pattern.compile("^([ \\t]*scheduleCron:[ \\t]*)(.*)$");

    /**
     * 手写 YAML 时未加引号的 cron（如 scheduleCron: * * * * * ?）会被当作别名/注释导致整份文件解析失败。
     * 解析前把该字段值统一包成单引号，兼容手工编辑；空值和行尾注释保持原样。
     */
    static String quoteScheduleCron(String text) {
        if (text == null) {
            return "";
        }
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                sb.append('\n');
            }
            String line = lines[i];
            //CRLF 文件先去掉行尾 \r，否则正则里的 . 不匹配 \r 导致整行跳过
            boolean carriageReturn = line.endsWith("\r");
            String content = carriageReturn ? line.substring(0, line.length() - 1) : line;
            java.util.regex.Matcher matcher = SCHEDULE_CRON_LINE.matcher(content);
            if (!matcher.matches()) {
                sb.append(line);
                continue;
            }
            String prefix = matcher.group(1);
            String rest = matcher.group(2);
            String suffix = "";
            int comment = rest.indexOf(" #");
            if (comment >= 0) {
                suffix = rest.substring(comment);
                rest = rest.substring(0, comment);
            }
            String value = rest.trim();
            boolean quoted = value.startsWith("'") || value.startsWith("\"");
            if (value.isEmpty() || quoted) {
                sb.append(line);
            } else {
                sb.append(prefix).append("'")
                        .append(value.replace("'", "''"))
                        .append("'").append(suffix)
                        .append(carriageReturn ? "\r" : "");
            }
        }
        return sb.toString();
    }

    private GeoUpdateSchedule readSchedule(Map<String, Object> values) {
        Object enabledValue = values.get("scheduleEnabled");
        String cron = stringValue(values.get("scheduleCron"));
        if (enabledValue == null && (cron == null || cron.isEmpty())) {
            return null;
        }
        boolean enabled = enabledValue instanceof Boolean
                ? (Boolean) enabledValue : Boolean.parseBoolean(stringValue(enabledValue));
        if (cron == null || cron.isEmpty()) {
            cron = GeoUpdateSchedule.DEFAULT_CRON;
        }
        try {
            return new GeoUpdateSchedule(enabled, cron);
        } catch (IllegalArgumentException e) {
            //已显式配置过但内容无效：关闭自动更新，不能回落到 intervalHours 把禁用重新打开
            log.warn("geo-settings.yml 中的定时更新配置无效，已关闭自动更新: {}", e.getMessage());
            return new GeoUpdateSchedule(false, GeoUpdateSchedule.DEFAULT_CRON);
        }
    }

    /** 页面保存：密码留空表示保持原密码，clearPassword=true 表示清除 */
    public synchronized GeoDownloadSettings saveFromApi(String mode, String proxyUrl, String username,
                                                        String password, boolean clearPassword) throws IOException {
        GeoDownloadSettings.Mode parsedMode = GeoDownloadSettings.Mode.parse(mode);
        String trimmedUsername = username == null ? "" : username.trim();
        //用户名改了还沿用旧密码会把旧密码配给新用户名，因此只在用户名不变时保留密码
        boolean usernameChanged = !trimmedUsername.equals(settings.getProxyUsername());
        String effectivePassword;
        if (parsedMode == GeoDownloadSettings.Mode.DIRECT || clearPassword) {
            effectivePassword = "";
        } else if (password != null && !password.isEmpty()) {
            effectivePassword = password;
        } else {
            effectivePassword = usernameChanged ? "" : settings.getProxyPassword();
        }
        GeoDownloadSettings fresh = new GeoDownloadSettings(parsedMode, proxyUrl, username, effectivePassword);
        save(fresh);
        return fresh;
    }

    public synchronized GeoUpdateSchedule saveSchedule(boolean enabled, String cron) throws IOException {
        GeoUpdateSchedule fresh = new GeoUpdateSchedule(enabled, cron);
        save(settings, fresh);
        return fresh;
    }

    public synchronized void save(GeoDownloadSettings fresh) throws IOException {
        save(fresh, schedule);
    }

    private void save(GeoDownloadSettings fresh, GeoUpdateSchedule freshSchedule) throws IOException {
        Path target = file.toAbsolutePath();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = Files.createTempFile(parent, "geo-settings", ".tmp");
        try {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("version", 1);
            values.put("mode", fresh.getMode().wireName());
            values.put("proxyUrl", fresh.getProxyUrl());
            values.put("proxyUsername", fresh.getProxyUsername());
            values.put("proxyPassword", fresh.getProxyPassword());
            if (freshSchedule != null) {
                values.put("scheduleEnabled", freshSchedule.isEnabled());
                values.put("scheduleCron", freshSchedule.getCron());
            }
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                new Yaml().dump(values, writer);
            }
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            settings = fresh;
            schedule = freshSchedule;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
