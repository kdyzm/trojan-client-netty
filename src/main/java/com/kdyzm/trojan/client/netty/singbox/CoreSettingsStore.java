package com.kdyzm.trojan.client.netty.singbox;

import lombok.extern.slf4j.Slf4j;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.Map;

/**
 * 内核设置持久化：data/core-settings.yml（手动指定的 sing-box 二进制路径）。
 * 写入使用同目录临时文件 + 原子移动；文件缺失、空值或解析失败时 binaryPath() 返回 null。
 */
@Slf4j
public class CoreSettingsStore {

    private static final String KEY_BINARY_PATH = "binaryPath";

    private final Path file;

    public CoreSettingsStore(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("内核设置文件路径不能为空");
        }
        this.file = file;
    }

    /**
     * 读取手动指定的 sing-box 二进制路径；文件不存在、为空或损坏时回退为 null，不抛异常。
     */
    public String binaryPath() {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) {
                return null;
            }
            Object loaded = new Yaml(new SafeConstructor()).load(text);
            if (!(loaded instanceof Map)) {
                log.warn("读取 core-settings.yml 失败：顶层结构不是映射，已忽略手动内核路径");
                return null;
            }
            Object value = ((Map<?, ?>) loaded).get(KEY_BINARY_PATH);
            if (value == null) {
                return null;
            }
            String path = String.valueOf(value).trim();
            return path.isEmpty() ? null : path;
        } catch (Exception e) {
            log.warn("读取 core-settings.yml 失败，已忽略手动内核路径: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 原子保存手动指定的二进制路径；空白字符串表示清除手动路径。
     */
    public synchronized void saveBinaryPath(String path) throws IOException {
        String value = path == null ? "" : path.trim();
        Path target = file.toAbsolutePath();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = Files.createTempFile(parent, "core-settings-", ".tmp");
        try {
            Map<String, Object> values = Collections.singletonMap(KEY_BINARY_PATH, value);
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                new Yaml().dump(values, writer);
            }
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
