package com.kdyzm.trojan.client.netty.properties;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.Reader;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/**
 * 用户表加载器：懒加载 + 文件 mtime 检测热更新。
 * 每次调用检查文件 lastModified，变更即全量重载并替换内存 map；
 * 文件缺失或解析失败时保留旧数据并告警（首次加载失败则抛出，由调用方决定）。
 * 方法整体 synchronized——调用频率低（每认证一次），换取无 volatile 的正确性。
 *
 * @author kdyzm
 * @date 2021/4/25
 */
@Component
@Slf4j
public class ConfigUtil {

    private Map<String, String> users = new HashMap<>();

    private long usersLastModified = -1;

    private final ConfigProperties configProperties;
    private final DataPaths dataPaths;

    @Autowired
    public ConfigUtil(ConfigProperties configProperties, DataPaths dataPaths) {
        this.configProperties = configProperties;
        this.dataPaths = dataPaths;
    }

    /**
     * 读取用户名密码（文件变更时自动重载）
     *
     * @return 用户名 → 密码（均已 trim）
     */
    public synchronized Map<String, String> getUsers() throws IOException {
        File file = dataPaths.usersFile().toFile();
        long modified = file.lastModified();
        if (modified != usersLastModified || usersLastModified == -1) {
            if (modified == 0L) {
                if (usersLastModified == -1) {
                    throw new IOException("用户文件不存在: " + dataPaths.usersFile());
                }
                //文件被删除：保留旧数据
                log.warn("用户文件不存在，保留上次加载的数据: {}", dataPaths.usersFile());
                usersLastModified = 0L;
                return users;
            }
            Properties properties = new Properties();
            try (Reader reader = new FileReader(file)) {
                properties.load(reader);
            } catch (IOException | IllegalArgumentException e) {
                if (usersLastModified == -1) {
                    if (e instanceof IOException) {
                        throw (IOException) e;
                    }
                    //首载即畸形内容：包装后快速失败
                    throw new IOException("用户文件解析失败: " + dataPaths.usersFile(), e);
                }
                //读取/解析失败：保留旧数据
                log.warn("读取用户文件失败，保留上次加载的数据: {}", dataPaths.usersFile(), e);
                usersLastModified = modified;
                return users;
            }
            Map<String, String> fresh = new HashMap<>();
            properties.forEach((key, value) -> fresh.put(key.toString().trim(), value.toString().trim()));
            users = fresh;
            usersLastModified = modified;
            log.info("用户配置已加载/更新，共 {} 个用户", users.size());
        }
        return users;
    }
}
