package com.kdyzm.trojan.client.netty.singbox;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ArchiveExtractorTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testZipExtractReturnsNestedBinary() throws Exception {
        byte[] binary = "zip-sing-box-binary".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("sing-box-1.14.12-linux-amd64/LICENSE", "license".getBytes(StandardCharsets.UTF_8));
        entries.put("sing-box-1.14.12-linux-amd64/sing-box", binary);
        Path archive = writeArchive("sing-box-1.14.12-linux-amd64.zip", zip(entries));
        Path destDir = tempFolder.newFolder("zip-dest").toPath();

        Path extracted = ArchiveExtractor.extract(archive, destDir);

        Path expected = destDir.toAbsolutePath().normalize()
                .resolve("sing-box-1.14.12-linux-amd64/sing-box");
        assertEquals(expected, extracted);
        assertTrue(Files.isRegularFile(extracted));
        assertArrayEquals(binary, Files.readAllBytes(extracted));
        assertEquals("license", new String(Files.readAllBytes(
                destDir.resolve("sing-box-1.14.12-linux-amd64/LICENSE")), StandardCharsets.UTF_8));
    }

    @Test
    public void testZipExtractReturnsWindowsExeBinary() throws Exception {
        byte[] binary = "windows-binary".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("sing-box-1.14.12-windows-amd64/sing-box.exe", binary);
        Path archive = writeArchive("sing-box-1.14.12-windows-amd64.zip", zip(entries));
        Path destDir = tempFolder.newFolder("win-dest").toPath();

        Path extracted = ArchiveExtractor.extract(archive, destDir);

        assertEquals(destDir.toAbsolutePath().normalize()
                .resolve("sing-box-1.14.12-windows-amd64/sing-box.exe"), extracted);
        assertArrayEquals(binary, Files.readAllBytes(extracted));
    }

    @Test
    public void testTarGzExtractReturnsBinary() throws Exception {
        byte[] binary = "tar-gz-sing-box-binary".getBytes(StandardCharsets.UTF_8);
        List<TarFile> files = new ArrayList<>();
        files.add(new TarFile("sing-box-1.14.12-linux-amd64/LICENSE", "license".getBytes(StandardCharsets.UTF_8)));
        files.add(new TarFile("sing-box-1.14.12-linux-amd64/sing-box", binary));
        Path archive = writeArchive("sing-box-1.14.12-linux-amd64.tar.gz", tarGz(files));
        Path destDir = tempFolder.newFolder("tar-dest").toPath();

        Path extracted = ArchiveExtractor.extract(archive, destDir);

        Path expected = destDir.toAbsolutePath().normalize()
                .resolve("sing-box-1.14.12-linux-amd64/sing-box");
        assertEquals(expected, extracted);
        assertTrue(Files.isRegularFile(extracted));
        assertArrayEquals(binary, Files.readAllBytes(extracted));
    }

    @Test
    public void testTgzExtensionSupported() throws Exception {
        byte[] binary = "tgz-binary".getBytes(StandardCharsets.UTF_8);
        List<TarFile> files = new ArrayList<>();
        files.add(new TarFile("sing-box-1.14.12-darwin-arm64/sing-box", binary));
        Path archive = writeArchive("sing-box-1.14.12-darwin-arm64.tgz", tarGz(files));
        Path destDir = tempFolder.newFolder("tgz-dest").toPath();

        Path extracted = ArchiveExtractor.extract(archive, destDir);

        assertArrayEquals(binary, Files.readAllBytes(extracted));
    }

    @Test
    public void testZipRejectsParentTraversal() throws Exception {
        Path root = tempFolder.getRoot().toPath();
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("../evil.txt", "evil".getBytes(StandardCharsets.UTF_8));
        Path archive = writeArchive("evil.zip", zip(entries));
        Path destDir = root.resolve("dest").toAbsolutePath();

        try {
            ArchiveExtractor.extract(archive, destDir);
            fail("包含 ../ 的 zip 条目应被拒绝");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("..") || expected.getMessage().contains("非法")
                    || expected.getMessage().contains("上级"));
        }
        assertFalse(Files.exists(root.resolve("evil.txt")));
    }

    @Test
    public void testZipRejectsBackslashTraversalAndAbsoluteEntries() throws Exception {
        Path root = tempFolder.getRoot().toPath();
        String absoluteEntry = root.resolve("abs-evil.txt").toAbsolutePath().toString();
        String[] unsafeNames = {"..\\evil.txt", "sing-box-1.14.12-linux-amd64/../../evil2.txt", absoluteEntry};
        for (int i = 0; i < unsafeNames.length; i++) {
            Map<String, byte[]> entries = new LinkedHashMap<>();
            entries.put(unsafeNames[i], "evil".getBytes(StandardCharsets.UTF_8));
            Path archive = writeArchive("evil-" + i + ".zip", zip(entries));
            Path destDir = root.resolve("dest-" + i);
            try {
                ArchiveExtractor.extract(archive, destDir);
                fail("非法路径条目应被拒绝: " + unsafeNames[i]);
            } catch (IOException expected) {
                // 预期异常
            }
        }
        assertFalse(Files.exists(root.resolve("evil.txt")));
        assertFalse(Files.exists(root.resolve("evil2.txt")));
        assertFalse(Files.exists(root.resolve("abs-evil.txt")));
    }

    @Test
    public void testTarGzRejectsParentTraversal() throws Exception {
        Path root = tempFolder.getRoot().toPath();
        List<TarFile> files = new ArrayList<>();
        files.add(new TarFile("../evil.txt", "evil".getBytes(StandardCharsets.UTF_8)));
        Path archive = writeArchive("evil.tar.gz", tarGz(files));
        Path destDir = root.resolve("tar-evil-dest");

        try {
            ArchiveExtractor.extract(archive, destDir);
            fail("包含 ../ 的 tar 条目应被拒绝");
        } catch (IOException expected) {
            // 预期异常
        }
        assertFalse(Files.exists(root.resolve("evil.txt")));
    }

    @Test
    public void testArchiveWithoutBinaryFailsAndCleansUpPartialFiles() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("sing-box-1.14.12-linux-amd64/LICENSE", "license".getBytes(StandardCharsets.UTF_8));
        entries.put("sing-box-1.14.12-linux-amd64/README.md", "readme".getBytes(StandardCharsets.UTF_8));
        Path archive = writeArchive("no-binary.zip", zip(entries));
        Path destDir = tempFolder.newFolder("no-binary-dest").toPath();

        try {
            ArchiveExtractor.extract(archive, destDir);
            fail("缺少 sing-box 可执行文件的压缩包应抛出 IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("sing-box"));
        }
        assertFalse(Files.exists(destDir.resolve("sing-box-1.14.12-linux-amd64/LICENSE")));
        assertFalse(Files.exists(destDir.resolve("sing-box-1.14.12-linux-amd64/README.md")));
    }

    @Test
    public void testUnsupportedArchiveFormatRejected() throws Exception {
        Path archive = writeArchive("sing-box.bin", "not-an-archive".getBytes(StandardCharsets.UTF_8));
        Path destDir = tempFolder.newFolder("unsupported-dest").toPath();
        try {
            ArchiveExtractor.extract(archive, destDir);
            fail("不支持的压缩格式应抛出 IOException");
        } catch (IOException expected) {
            // 预期异常
        }
    }

    private Path writeArchive(String name, byte[] content) throws IOException {
        Path file = tempFolder.getRoot().toPath().resolve(name);
        Files.write(file, content);
        return file;
    }

    static byte[] zip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    static final class TarFile {
        final String name;
        final byte[] content;

        TarFile(String name, byte[] content) {
            this.name = name;
            this.content = content;
        }
    }

    static byte[] tarGz(List<TarFile> files) throws IOException {
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        for (TarFile file : files) {
            byte[] header = tarHeader(file.name, file.content.length);
            tar.write(header);
            tar.write(file.content);
            int padding = (512 - (file.content.length % 512)) % 512;
            if (padding > 0) {
                tar.write(new byte[padding]);
            }
        }
        tar.write(new byte[1024]);
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(gz)) {
            gzip.write(tar.toByteArray());
        }
        return gz.toByteArray();
    }

    private static byte[] tarHeader(String name, int size) throws IOException {
        byte[] header = new byte[512];
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        if (nameBytes.length > 100) {
            throw new IOException("测试文件名过长");
        }
        System.arraycopy(nameBytes, 0, header, 0, nameBytes.length);
        putAscii(header, 100, "0000755\0");
        putAscii(header, 108, "0000000\0");
        putAscii(header, 116, "0000000\0");
        putAscii(header, 124, String.format("%011o", size) + "\0");
        putAscii(header, 136, "00000000000\0");
        for (int i = 148; i < 156; i++) {
            header[i] = (byte) ' ';
        }
        header[156] = (byte) '0';
        putAscii(header, 257, "ustar\0");
        putAscii(header, 263, "00");
        int checksum = 0;
        for (byte b : header) {
            checksum += b & 0xff;
        }
        putAscii(header, 148, String.format("%06o\0 ", checksum));
        return header;
    }

    private static void putAscii(byte[] target, int offset, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, target, offset, bytes.length);
    }
}
