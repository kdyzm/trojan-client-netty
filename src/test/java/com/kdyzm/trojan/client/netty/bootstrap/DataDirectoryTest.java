package com.kdyzm.trojan.client.netty.bootstrap;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DataDirectoryTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File cwd() {
        return tempFolder.getRoot();
    }

    private void touch(String name) throws Exception {
        File file = new File(cwd(), name);
        if ("logs".equals(name)) {
            assertTrue(file.mkdir());
        } else {
            Files.write(file.toPath(), new byte[0]);
        }
    }

    private void writeDataConfig() throws Exception {
        Path data = cwd().toPath().resolve("data");
        Files.createDirectories(data);
        Files.write(data.resolve("config.yml"), new byte[0]);
    }

    @Test
    public void testExplicitWinsOverEnvAndDefault() throws Exception {
        writeDataConfig();
        File explicit = tempFolder.newFolder("custom");
        Files.write(explicit.toPath().resolve("config.yml"), new byte[0]);

        DataDirectory.Resolution result = DataDirectory.resolve(
                explicit.getAbsolutePath(), "env-dir", "data", cwd());

        assertEquals(DataDirectory.Status.READY, result.getStatus());
        assertEquals(explicit.toPath().toAbsolutePath().normalize(), result.getDataDir());
    }

    @Test
    public void testEnvWinsOverDefault() throws Exception {
        File envDir = tempFolder.newFolder("env-data");
        Files.write(envDir.toPath().resolve("config.yml"), new byte[0]);

        DataDirectory.Resolution result = DataDirectory.resolve(null, envDir.getAbsolutePath(), "data", cwd());

        assertEquals(DataDirectory.Status.READY, result.getStatus());
        assertEquals(envDir.toPath().toAbsolutePath().normalize(), result.getDataDir());
    }

    @Test
    public void testDefaultDataDirIsResolvedAgainstCwd() throws Exception {
        writeDataConfig();

        DataDirectory.Resolution result = DataDirectory.resolve(null, null, "data", cwd());

        assertEquals(DataDirectory.Status.READY, result.getStatus());
        assertEquals(cwd().toPath().resolve("data").toAbsolutePath().normalize(), result.getDataDir());
    }

    @Test
    public void testLegacyLayoutIsDetected() throws Exception {
        touch("config.yml");
        touch("geoip.dat");
        touch("geosite.dat");
        touch("rules.yml");
        touch("users.properties");
        touch("pac.txt");
        touch("geo-meta.properties");
        touch("logs");

        DataDirectory.Resolution result = DataDirectory.resolve(null, null, "data", cwd());

        assertEquals(DataDirectory.Status.LEGACY_LAYOUT, result.getStatus());
        assertEquals(8, result.getLegacyEntries().size());
        String message = DataDirectory.describe(result);
        assertTrue(message.contains("旧版根目录运行文件"));
        assertTrue(message.contains("for f in config.yml"));
        assertTrue(message.contains("PowerShell"));
        assertTrue(message.contains(result.getDataDir().toString().replace('\\', '/')));
        assertFalse("提示中不能声称已自动移动", message.contains("已移动"));
    }

    @Test
    public void testMissingEverythingNeedsInit() throws Exception {
        DataDirectory.Resolution result = DataDirectory.resolve(null, null, "data", cwd());

        assertEquals(DataDirectory.Status.MISSING_CONFIG, result.getStatus());
        assertTrue(result.getLegacyEntries().isEmpty());
        String message = DataDirectory.describe(result);
        assertTrue(message.contains("缺少 config.yml"));
        assertTrue(message.contains("DATA_DIR="));
        assertTrue(message.contains("cp config.example.yml \"$DATA_DIR\"/config.yml"));
    }

    @Test
    public void testCustomDirCommandsUseResolvedDirectory() throws Exception {
        touch("config.yml");
        File custom = tempFolder.newFolder("custom-data");
        String customPath = custom.getPath();

        DataDirectory.Resolution legacy = DataDirectory.resolve(customPath, null, "data", cwd());
        assertEquals(DataDirectory.Status.LEGACY_LAYOUT, legacy.getStatus());
        String legacyMessage = DataDirectory.describe(legacy);
        assertTrue(legacyMessage.contains(customPath.replace('\\', '/')));
        assertTrue(legacyMessage.contains("$DATA_DIR"));
        assertFalse(legacyMessage.contains("mkdir -p data"));

        File freshCwd = tempFolder.newFolder("fresh-root");
        DataDirectory.Resolution missing = DataDirectory.resolve(
                freshCwd.toPath().resolve("empty-data").toString(), null, "data", freshCwd);
        String initMessage = DataDirectory.describe(missing);
        assertTrue(initMessage.contains(missing.getDataDir().toString().replace('\\', '/')));
        assertTrue(initMessage.contains("\"$DATA_DIR\"/config.yml"));
    }

    @Test
    public void testDataReadyButLegacyResidueIsWarningOnly() throws Exception {
        writeDataConfig();
        touch("config.yml");

        DataDirectory.Resolution result = DataDirectory.resolve(null, null, "data", cwd());

        assertEquals(DataDirectory.Status.READY, result.getStatus());
        assertEquals(1, result.getLegacyEntries().size());
    }

    @Test
    public void testExplicitPathToFileIsInvalid() throws Exception {
        File notDir = tempFolder.newFile("not-a-dir");

        DataDirectory.Resolution result = DataDirectory.resolve(
                notDir.getAbsolutePath(), null, "data", cwd());

        assertEquals(DataDirectory.Status.INVALID_DIR, result.getStatus());
        assertTrue(DataDirectory.describe(result).contains("不是目录"));
    }

    @Test
    public void testDataDirEqualsCwdSkipsLegacyDetection() throws Exception {
        touch("config.yml");
        touch("rules.yml");

        DataDirectory.Resolution result = DataDirectory.resolve(".", null, "data", cwd());

        assertEquals(DataDirectory.Status.READY, result.getStatus());
        assertTrue("数据目录就是工作目录时不应把生效文件当作旧文件", result.getLegacyEntries().isEmpty());
    }

    @Test
    public void testRunSetsPropertyAndWarnsLegacyBlacklist() throws Exception {
        writeDataConfig();
        touch("blacklist.html");
        String previous = System.getProperty(DataDirectory.DATA_DIR_PROPERTY);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            int code = DataDirectory.run(null, null, "data", cwd(),
                    new PrintStream(out, true, "UTF-8"));

            assertEquals(0, code);
            assertEquals(cwd().toPath().resolve("data").toAbsolutePath().normalize().toString(),
                    System.getProperty(DataDirectory.DATA_DIR_PROPERTY));
            assertTrue(out.toString("UTF-8").contains("blacklist.html 已不再生效"));
        } finally {
            restoreProperty(previous);
        }
    }

    @Test
    public void testRunFailureDoesNotSetPropertyOrCreateDir() throws Exception {
        String previous = System.getProperty(DataDirectory.DATA_DIR_PROPERTY);
        System.clearProperty(DataDirectory.DATA_DIR_PROPERTY);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            int code = DataDirectory.run(null, null, "data", cwd(),
                    new PrintStream(out, true, "UTF-8"));

            assertEquals(1, code);
            assertNull(System.getProperty(DataDirectory.DATA_DIR_PROPERTY));
            assertFalse("失败时不得创建数据目录", new File(cwd(), "data").exists());
            assertTrue(out.toString("UTF-8").contains("缺少 config.yml"));
        } finally {
            restoreProperty(previous);
        }
    }

    @Test
    public void testRunRejectsInvalidPath() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = DataDirectory.run("bad" + (char) 0 + "path", null, "data", cwd(),
                new PrintStream(out, true, "UTF-8"));

        assertEquals(1, code);
        assertTrue(out.toString("UTF-8").contains("数据目录路径非法"));
    }

    private void restoreProperty(String previous) {
        if (previous == null) {
            System.clearProperty(DataDirectory.DATA_DIR_PROPERTY);
        } else {
            System.setProperty(DataDirectory.DATA_DIR_PROPERTY, previous);
        }
    }
}
