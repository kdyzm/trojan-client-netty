package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.properties.DataPaths;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import javax.annotation.PostConstruct;
import java.io.BufferedReader;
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
 * Geo 下载设置的持久化：data/geo-settings.yml，原子写入，启动时加载。
 * 文件不存在或损坏时回落到直连，不阻断启动。
 */
@Slf4j
@Component
public class GeoDownloadSettingsStore {

    private final Path file;
    private volatile GeoDownloadSettings settings = GeoDownloadSettings.direct();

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

    public synchronized void load() {
        if (!Files.isRegularFile(file)) {
            settings = GeoDownloadSettings.direct();
            return;
        }
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Map<String, Object> values = new Yaml().load(reader);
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
        } catch (Exception e) {
            log.warn("读取 Geo 下载设置失败，回落为直连: {}", e.getMessage());
            settings = GeoDownloadSettings.direct();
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

    public synchronized void save(GeoDownloadSettings fresh) throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = Files.createTempFile(parent == null ? file.toAbsolutePath().getParent() : parent,
                "geo-settings", ".tmp");
        try {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("version", 1);
            values.put("mode", fresh.getMode().wireName());
            values.put("proxyUrl", fresh.getProxyUrl());
            values.put("proxyUsername", fresh.getProxyUsername());
            values.put("proxyPassword", fresh.getProxyPassword());
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                new Yaml().dump(values, writer);
            }
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            settings = fresh;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
