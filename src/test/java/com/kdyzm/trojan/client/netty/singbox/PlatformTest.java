package com.kdyzm.trojan.client.netty.singbox;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class PlatformTest {

    @Test
    public void testWindowsAmd64() {
        Platform platform = Platform.forOsArch("Windows 10", "amd64");
        assertEquals("windows-amd64", platform.id());
        assertEquals("windows", platform.os());
        assertEquals("amd64", platform.arch());
        assertEquals("sing-box.exe", platform.binaryName());
        assertEquals("sing-box-1.14.12-windows-amd64.zip", platform.assetName("1.14.12"));
    }

    @Test
    public void testWindowsArm64() {
        Platform platform = Platform.forOsArch("Windows 11", "aarch64");
        assertEquals("windows-arm64", platform.id());
        assertEquals("sing-box.exe", platform.binaryName());
        assertEquals("sing-box-1.14.12-windows-arm64.zip", platform.assetName("1.14.12"));
    }

    @Test
    public void testLinuxAarch64UsesTarGz() {
        Platform platform = Platform.forOsArch("Linux", "aarch64");
        assertEquals("linux-arm64", platform.id());
        assertEquals("sing-box", platform.binaryName());
        assertEquals("sing-box-1.14.12-linux-arm64.tar.gz", platform.assetName("1.14.12"));
    }

    @Test
    public void testLinuxAmd64UsesTarGz() {
        Platform platform = Platform.forOsArch("Linux", "amd64");
        assertEquals("linux-amd64", platform.id());
        assertEquals("sing-box-1.14.12-linux-amd64.tar.gz", platform.assetName("1.14.12"));
    }

    @Test
    public void testMacX8664MapsToDarwinAmd64() {
        Platform platform = Platform.forOsArch("Mac OS X", "x86_64");
        assertEquals("darwin-amd64", platform.id());
        assertEquals("sing-box", platform.binaryName());
        assertEquals("sing-box-1.14.12-darwin-amd64.tar.gz", platform.assetName("1.14.12"));
    }

    @Test
    public void testMacOsXNameVariantsMapToDarwin() {
        assertEquals("darwin-arm64", Platform.forOsArch("macOS", "arm64").id());
        assertEquals("darwin-amd64", Platform.forOsArch("Darwin", "x86_64").id());
    }

    @Test
    public void testDetectMatchesCurrentJvmProperties() {
        Platform detected = Platform.detect();
        Platform expected = Platform.forOsArch(System.getProperty("os.name"), System.getProperty("os.arch"));
        assertEquals(expected, detected);
    }

    @Test
    public void testUnknownOsOrArchRejected() {
        assertRejected("Plan 9", "amd64");
        assertRejected("FreeBSD", "amd64");
        assertRejected("Linux", "mips64");
        assertRejected("Linux", "x86");
        assertRejected(null, "amd64");
        assertRejected("Linux", null);
        assertRejected("  ", "amd64");
    }

    @Test
    public void testAssetNameRejectsBlankVersion() {
        Platform platform = Platform.forOsArch("Linux", "amd64");
        try {
            platform.assetName("  ");
            fail("空白版本号应抛出 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // 预期异常
        }
        try {
            platform.assetName(null);
            fail("空版本号应抛出 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // 预期异常
        }
    }

    @Test
    public void testSingBoxReleaseVersionUrlsAndSha256() {
        assertEquals("1.14.12", SingBoxRelease.VERSION);

        assertRelease(Platform.forOsArch("Windows 10", "amd64"), "windows-amd64",
                "sing-box-1.14.12-windows-amd64.zip",
                "9ac21f14aa2b5e7c9f93109959403fcdbce16932af774e134c34f0ee0da89a47");
        assertRelease(Platform.forOsArch("Windows 10", "aarch64"), "windows-arm64",
                "sing-box-1.14.12-windows-arm64.zip",
                "06d435793cb06700ce52d8bcc09afbe8107265fc7e7ff733d612bc20720273ee");
        assertRelease(Platform.forOsArch("Linux", "amd64"), "linux-amd64",
                "sing-box-1.14.12-linux-amd64.tar.gz",
                "46c37c49897680f296d2af2b142ddc02fce6f9db139ffbf51b61389f6c22be2a");
        assertRelease(Platform.forOsArch("Linux", "aarch64"), "linux-arm64",
                "sing-box-1.14.12-linux-arm64.tar.gz",
                "7dcf7445d816d8a0069255625a70836bb1ff5750c7422d8a13ce74c0a3a19ff6");
        assertRelease(Platform.forOsArch("Mac OS X", "x86_64"), "darwin-amd64",
                "sing-box-1.14.12-darwin-amd64.tar.gz",
                "e98badddfa0b9fb19dd877dcf2c880cdd8c45974372abd4ef14b747643e6610b");
        assertRelease(Platform.forOsArch("Mac OS X", "aarch64"), "darwin-arm64",
                "sing-box-1.14.12-darwin-arm64.tar.gz",
                "3adef96d98ba1801b4f6af092a43f98d72bfffd773ce5b8a1e1f3b6f055c5e82");
    }

    private static void assertRelease(Platform platform, String id, String assetName, String sha256) {
        assertEquals(id, platform.id());
        assertEquals(assetName, platform.assetName(SingBoxRelease.VERSION));
        assertEquals("https://github.com/SagerNet/sing-box/releases/download/v1.14.12/" + assetName,
                SingBoxRelease.downloadUrl(platform));
        assertEquals(sha256, SingBoxRelease.sha256(platform));
    }

    private static void assertRejected(String osName, String arch) {
        try {
            Platform.forOsArch(osName, arch);
            fail("不支持的平台应抛出 IllegalArgumentException: " + osName + "/" + arch);
        } catch (IllegalArgumentException expected) {
            // 预期异常
        }
    }
}
