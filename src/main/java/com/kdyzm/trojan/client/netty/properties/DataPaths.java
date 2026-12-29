package com.kdyzm.trojan.client.netty.properties;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 运行期文件路径解析：config 内相对路径统一相对 data 目录，绝对路径原样使用。
 */
@Component
public class DataPaths {

    private final ConfigProperties properties;
    private volatile Path baseDir;

    @Autowired
    public DataPaths(ConfigProperties properties) {
        this.properties = properties;
    }

    /** 测试用：直接指定数据目录 */
    public DataPaths(ConfigProperties properties, String dataDir) {
        this(properties);
        this.baseDir = normalize(dataDir);
    }

    @Value("${trojan.data.dir:data}")
    public void setDataDir(String dataDir) {
        this.baseDir = normalize(dataDir);
    }

    public Path dataDir() {
        if (baseDir == null) {
            baseDir = normalize("data");
        }
        return baseDir;
    }

    public Path resolve(String configured) {
        if (configured == null || configured.trim().isEmpty()) {
            return dataDir();
        }
        Path path = Paths.get(configured.trim());
        return path.isAbsolute() ? path.normalize() : dataDir().resolve(path).normalize();
    }

    public Path usersFile() {
        return resolve(properties.getAuthenticationPath());
    }

    public Path pacFile() {
        return resolve(properties.getPacFilePath());
    }

    public Path rulesFile() {
        return resolve(properties.getRulesPath());
    }

    public Path geoipFile() {
        return resolve(properties.getGeoipPath());
    }

    public Path geositeFile() {
        return resolve(properties.getGeositePath());
    }

    public Path nodesFile() {
        return dataDir().resolve("nodes.yml");
    }

    /** sing-box 内核及运行期文件目录：data/core */
    public Path coreDir() {
        return dataDir().resolve("core");
    }

    /** 内核设置（手动指定的二进制路径等）：data/core-settings.yml */
    public Path coreSettingsFile() {
        return dataDir().resolve("core-settings.yml");
    }

    public Path geoSettingsFile() {
        return dataDir().resolve("geo-settings.yml");
    }

    public Path geoHistoryFile() {
        return dataDir().resolve("geo-history.jsonl");
    }

    private static Path normalize(String dataDir) {
        String value = dataDir == null || dataDir.trim().isEmpty() ? "data" : dataDir.trim();
        return Paths.get(value).toAbsolutePath().normalize();
    }
}
