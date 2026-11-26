package com.kdyzm.trojan.client.netty.bootstrap;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 启动引导：解析运行期数据目录、检测旧版根目录布局，失败时打印迁移/初始化指引并退出。
 * 本类不使用 SLF4J，确保日志系统在系统属性写入之后才初始化。
 */
public final class DataDirectory {

    public static final String DATA_DIR_PROPERTY = "trojan.data.dir";
    public static final String DATA_DIR_ENV = "TROJAN_DATA_DIR";
    static final String DEFAULT_DIR = "data";
    static final String CONFIG_FILE = "config.yml";

    static final List<String> LEGACY_ENTRIES = Collections.unmodifiableList(Arrays.asList(
            "config.yml", "users.properties", "pac.txt", "rules.yml",
            "geoip.dat", "geosite.dat", "geo-meta.properties", "logs"));

    public enum Status {
        READY, LEGACY_LAYOUT, MISSING_CONFIG, INVALID_DIR
    }

    public static final class Resolution {

        private final Status status;
        private final Path dataDir;
        private final List<String> legacyEntries;

        Resolution(Status status, Path dataDir, List<String> legacyEntries) {
            this.status = status;
            this.dataDir = dataDir;
            this.legacyEntries = Collections.unmodifiableList(new ArrayList<>(legacyEntries));
        }

        public Status getStatus() {
            return status;
        }

        public Path getDataDir() {
            return dataDir;
        }

        public List<String> getLegacyEntries() {
            return legacyEntries;
        }

        public Path getConfigFile() {
            return dataDir.resolve(CONFIG_FILE);
        }
    }

    private DataDirectory() {
    }

    /** 生产入口：解析、校验、写系统属性；失败时以非零码退出。 */
    public static void bootstrap() {
        Resolution resolution = resolve(System.getProperty(DATA_DIR_PROPERTY),
                System.getenv(DATA_DIR_ENV), DEFAULT_DIR, new File("."));
        if (resolution.getStatus() != Status.READY) {
            System.err.println(describe(resolution));
            System.exit(1);
            return;
        }
        System.setProperty(DATA_DIR_PROPERTY, resolution.getDataDir().toString());
        if (!resolution.getLegacyEntries().isEmpty()) {
            System.err.println("[警告] 检测到根目录旧文件，已按数据目录 " + resolution.getDataDir()
                    + " 运行，以下旧文件被忽略：" + String.join(", ", resolution.getLegacyEntries()));
        }
    }

    public static Resolution resolve(String explicit, String env, String defaultDir, File cwd) {
        String configured = isBlank(explicit) ? (isBlank(env) ? defaultDir : env) : explicit;
        Path base = cwd.toPath().toAbsolutePath().normalize();
        Path dataDir = Paths.get(configured);
        if (!dataDir.isAbsolute()) {
            dataDir = base.resolve(configured);
        }
        dataDir = dataDir.toAbsolutePath().normalize();
        List<String> legacy = legacyEntries(base);

        if (Files.exists(dataDir) && !Files.isDirectory(dataDir)) {
            return new Resolution(Status.INVALID_DIR, dataDir, legacy);
        }
        if (Files.isRegularFile(dataDir.resolve(CONFIG_FILE))) {
            return new Resolution(Status.READY, dataDir, legacy);
        }
        if (!legacy.isEmpty()) {
            return new Resolution(Status.LEGACY_LAYOUT, dataDir, legacy);
        }
        return new Resolution(Status.MISSING_CONFIG, dataDir, legacy);
    }

    static List<String> legacyEntries(Path cwd) {
        List<String> found = new ArrayList<>();
        for (String name : LEGACY_ENTRIES) {
            if (Files.exists(cwd.resolve(name))) {
                found.add(name);
            }
        }
        return found;
    }

    public static String describe(Resolution resolution) {
        switch (resolution.getStatus()) {
            case INVALID_DIR:
                return "[启动失败] 数据目录路径不是目录：" + resolution.getDataDir();
            case LEGACY_LAYOUT:
                return legacyMessage(resolution);
            case MISSING_CONFIG:
                return initMessage(resolution);
            default:
                return "";
        }
    }

    private static String legacyMessage(Resolution resolution) {
        String bashDir = bashPath(resolution);
        String psDir = resolution.getDataDir().toString();
        StringBuilder sb = new StringBuilder();
        sb.append("[启动失败] 检测到旧版根目录运行文件，数据目录布局已启用。\n\n");
        sb.append("请先停止程序并手动迁移（Git Bash / macOS / Linux）：\n");
        sb.append("  DATA_DIR=\"").append(bashDir).append("\"\n");
        sb.append("  mkdir -p \"$DATA_DIR\"\n");
        sb.append("  for f in config.yml users.properties pac.txt rules.yml geoip.dat geosite.dat geo-meta.properties; do\n");
        sb.append("    [ -e \"$f\" ] && mv \"$f\" \"$DATA_DIR\"/\n");
        sb.append("  done\n");
        sb.append("  [ -d logs ] && mv logs \"$DATA_DIR\"/logs\n\n");
        sb.append("PowerShell：\n");
        sb.append("  $DATA_DIR = '").append(psDir).append("'\n");
        sb.append("  New-Item -ItemType Directory -Force $DATA_DIR | Out-Null\n");
        sb.append("  $files = 'config.yml','users.properties','pac.txt','rules.yml','geoip.dat','geosite.dat','geo-meta.properties'\n");
        sb.append("  foreach ($f in $files) { if (Test-Path $f) { Move-Item $f $DATA_DIR } }\n");
        sb.append("  if (Test-Path logs) { Move-Item logs (Join-Path $DATA_DIR 'logs') }\n\n");
        sb.append("实际检测到：").append(String.join(", ", resolution.getLegacyEntries())).append("\n");
        sb.append("完成后重新启动。");
        return sb.toString();
    }

    private static String initMessage(Resolution resolution) {
        return "[启动失败] 数据目录缺少 config.yml：" + resolution.getConfigFile() + "\n\n"
                + "请初始化（Git Bash / macOS / Linux）：\n"
                + "  DATA_DIR=\"" + bashPath(resolution) + "\"\n"
                + "  mkdir -p \"$DATA_DIR\"\n"
                + "  cp config.example.yml \"$DATA_DIR\"/config.yml\n"
                + "  cp users.properties.example \"$DATA_DIR\"/users.properties\n"
                + "  cp pac.txt.example \"$DATA_DIR\"/pac.txt\n\n"
                + "编辑 " + resolution.getConfigFile() + " 填写 trojan 服务端与密码后重新启动。";
    }

    private static String bashPath(Resolution resolution) {
        return resolution.getDataDir().toString().replace('\\', '/');
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
