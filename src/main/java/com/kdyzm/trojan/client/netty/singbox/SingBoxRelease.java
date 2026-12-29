package com.kdyzm.trojan.client.netty.singbox;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * 固定版本的 sing-box 官方发行信息：版本号、下载地址与各平台 SHA-256 校验值。
 */
public final class SingBoxRelease {

    /** 固定支持的 sing-box 版本，与 SingBoxConfigBuilder 字段核验版本保持一致 */
    public static final String VERSION = "1.14.12";

    private static final String DOWNLOAD_BASE =
            "https://github.com/SagerNet/sing-box/releases/download/v" + VERSION + "/";

    private static final Map<String, String> SHA256;

    static {
        Map<String, String> hashes = new HashMap<>();
        hashes.put("windows-amd64", "9ac21f14aa2b5e7c9f93109959403fcdbce16932af774e134c34f0ee0da89a47");
        hashes.put("windows-arm64", "06d435793cb06700ce52d8bcc09afbe8107265fc7e7ff733d612bc20720273ee");
        hashes.put("linux-amd64", "46c37c49897680f296d2af2b142ddc02fce6f9db139ffbf51b61389f6c22be2a");
        hashes.put("linux-arm64", "7dcf7445d816d8a0069255625a70836bb1ff5750c7422d8a13ce74c0a3a19ff6");
        hashes.put("darwin-amd64", "e98badddfa0b9fb19dd877dcf2c880cdd8c45974372abd4ef14b747643e6610b");
        hashes.put("darwin-arm64", "3adef96d98ba1801b4f6af092a43f98d72bfffd773ce5b8a1e1f3b6f055c5e82");
        SHA256 = Collections.unmodifiableMap(hashes);
    }

    private SingBoxRelease() {
    }

    /** 对应平台的官方发行包下载地址 */
    public static String downloadUrl(Platform platform) {
        if (platform == null) {
            throw new IllegalArgumentException("平台不能为空");
        }
        return DOWNLOAD_BASE + platform.assetName(VERSION);
    }

    /** 对应平台发行包的期望 SHA-256（小写 hex）；未知平台抛 IllegalArgumentException */
    public static String sha256(Platform platform) {
        if (platform == null) {
            throw new IllegalArgumentException("平台不能为空");
        }
        String hash = SHA256.get(platform.id());
        if (hash == null) {
            throw new IllegalArgumentException("不支持的 sing-box 平台: " + platform.id());
        }
        return hash;
    }
}
