package com.kdyzm.trojan.client.netty.singbox;

import java.util.Locale;
import java.util.Objects;

/**
 * sing-box 发行包对应的平台标识（windows/linux/darwin × amd64/arm64）。
 * 平台名与架构由 os.name / os.arch 归一化得到；不支持的平台明确抛出 IllegalArgumentException。
 */
public final class Platform {

    private static final Platform WINDOWS_AMD64 = new Platform("windows", "amd64");
    private static final Platform WINDOWS_ARM64 = new Platform("windows", "arm64");
    private static final Platform LINUX_AMD64 = new Platform("linux", "amd64");
    private static final Platform LINUX_ARM64 = new Platform("linux", "arm64");
    private static final Platform DARWIN_AMD64 = new Platform("darwin", "amd64");
    private static final Platform DARWIN_ARM64 = new Platform("darwin", "arm64");

    private final String os;
    private final String arch;
    private final String id;

    private Platform(String os, String arch) {
        this.os = os;
        this.arch = arch;
        this.id = os + "-" + arch;
    }

    /** 按当前 JVM 的 os.name / os.arch 检测平台 */
    public static Platform detect() {
        return forOsArch(System.getProperty("os.name"), System.getProperty("os.arch"));
    }

    /**
     * 把 os.name / os.arch 映射为受支持的平台；未知值抛 IllegalArgumentException。
     */
    public static Platform forOsArch(String osName, String arch) {
        String normalizedOs = normalizeOs(osName);
        String normalizedArch = normalizeArch(arch);
        if ("windows".equals(normalizedOs)) {
            return "arm64".equals(normalizedArch) ? WINDOWS_ARM64 : WINDOWS_AMD64;
        }
        if ("linux".equals(normalizedOs)) {
            return "arm64".equals(normalizedArch) ? LINUX_ARM64 : LINUX_AMD64;
        }
        if ("darwin".equals(normalizedOs)) {
            return "arm64".equals(normalizedArch) ? DARWIN_ARM64 : DARWIN_AMD64;
        }
        throw new IllegalArgumentException("不支持的平台: " + osName + "/" + arch);
    }

    private static String normalizeOs(String osName) {
        if (osName == null || osName.trim().isEmpty()) {
            throw new IllegalArgumentException("无法识别操作系统: " + osName);
        }
        String lower = osName.trim().toLowerCase(Locale.ROOT);
        // 注意 darwin 包含子串 win，必须先判断 mac/darwin
        if (lower.contains("darwin") || lower.contains("mac") || lower.contains("os x")) {
            return "darwin";
        }
        if (lower.contains("windows") || lower.startsWith("win")) {
            return "windows";
        }
        if (lower.contains("linux")) {
            return "linux";
        }
        throw new IllegalArgumentException("不支持的操作系统: " + osName);
    }

    private static String normalizeArch(String arch) {
        if (arch == null || arch.trim().isEmpty()) {
            throw new IllegalArgumentException("无法识别 CPU 架构: " + arch);
        }
        String lower = arch.trim().toLowerCase(Locale.ROOT);
        if ("amd64".equals(lower) || "x86_64".equals(lower) || "x64".equals(lower)) {
            return "amd64";
        }
        if ("arm64".equals(lower) || "aarch64".equals(lower)) {
            return "arm64";
        }
        throw new IllegalArgumentException("不支持的 CPU 架构: " + arch);
    }

    /** 平台标识，如 linux-amd64 */
    public String id() {
        return id;
    }

    /** 操作系统标识：windows / linux / darwin */
    public String os() {
        return os;
    }

    /** 架构标识：amd64 / arm64 */
    public String arch() {
        return arch;
    }

    /** 可执行文件名：Windows 为 sing-box.exe，其余为 sing-box */
    public String binaryName() {
        return "windows".equals(os) ? "sing-box.exe" : "sing-box";
    }

    /**
     * 对应版本的官方发行包名称：Windows 为 .zip，Linux/macOS 为 .tar.gz。
     * 版本号前后空白会忽略，兼容带前导 v 的写法。
     */
    public String assetName(String version) {
        String normalized = version == null ? "" : version.trim();
        if (normalized.startsWith("v") || normalized.startsWith("V")) {
            normalized = normalized.substring(1);
        }
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("sing-box 版本号不能为空");
        }
        String extension = "windows".equals(os) ? "zip" : "tar.gz";
        return "sing-box-" + normalized + "-" + id + "." + extension;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Platform)) {
            return false;
        }
        Platform platform = (Platform) o;
        return id.equals(platform.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }

    @Override
    public String toString() {
        return id;
    }
}
