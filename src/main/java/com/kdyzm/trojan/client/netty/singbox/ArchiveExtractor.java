package com.kdyzm.trojan.client.netty.singbox;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 解压 sing-box 发行包：支持 .zip 与 .tar.gz/.tgz。
 * 拒绝包含上级目录（..）、绝对路径或盘符的条目；解压完成后返回包内 sing-box / sing-box.exe 路径。
 */
public final class ArchiveExtractor {

    private static final String UNIX_BINARY_NAME = "sing-box";
    private static final String WINDOWS_BINARY_NAME = "sing-box.exe";
    private static final int BUFFER_SIZE = 8192;
    private static final int TAR_BLOCK_SIZE = 512;
    private static final int MAX_LONG_NAME_BYTES = 64 * 1024;

    private ArchiveExtractor() {
    }

    public static Path extract(Path archive, Path destDir) throws IOException {
        if (archive == null || destDir == null) {
            throw new IOException("压缩包与目标目录不能为空");
        }
        String archiveName = archive.getFileName() == null
                ? "" : archive.getFileName().toString().toLowerCase(Locale.ROOT);
        Path root = destDir.toAbsolutePath().normalize();
        Extraction extraction = new Extraction(root);
        try {
            if (archiveName.endsWith(".zip")) {
                extractZip(archive, extraction);
            } else if (archiveName.endsWith(".tar.gz") || archiveName.endsWith(".tgz")) {
                extractTarGz(archive, extraction);
            } else {
                throw new IOException("不支持的 sing-box 压缩包格式: " + archive.getFileName());
            }
            if (extraction.binaryPath == null) {
                throw new IOException("压缩包中未找到 sing-box 可执行文件: " + archive.getFileName());
            }
            return extraction.binaryPath;
        } catch (IOException e) {
            extraction.cleanup();
            throw e;
        } catch (RuntimeException e) {
            extraction.cleanup();
            throw e;
        }
    }

    private static void extractZip(Path archive, Extraction extraction) throws IOException {
        try (InputStream fileIn = Files.newInputStream(archive);
             ZipInputStream zip = new ZipInputStream(new BufferedInputStream(fileIn), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String entryName = entry.getName();
                Path target = extraction.resolve(entryName);
                boolean directory = entry.isDirectory() || entryName.endsWith("/") || entryName.endsWith("\\");
                if (directory) {
                    extraction.createDirsTracked(target);
                } else {
                    if (target.equals(extraction.root)) {
                        throw new IOException("非法的文件条目: " + entryName);
                    }
                    extraction.createDirsTracked(target.getParent());
                    extraction.createdFiles.add(target);
                    try (OutputStream out = Files.newOutputStream(target)) {
                        copyAll(zip, out);
                    }
                    extraction.recordBinary(target);
                }
                zip.closeEntry();
            }
        }
    }

    private static void extractTarGz(Path archive, Extraction extraction) throws IOException {
        try (InputStream fileIn = Files.newInputStream(archive);
             GZIPInputStream gzip = new GZIPInputStream(new BufferedInputStream(fileIn))) {
            byte[] header = new byte[TAR_BLOCK_SIZE];
            String pendingLongName = null;
            while (true) {
                if (!readFullyOrEof(gzip, header)) {
                    break;
                }
                if (isZeroBlock(header)) {
                    break;
                }
                long size = parseTarSize(header);
                int type = header[156] & 0xff;

                // PAX 扩展头（x/g）与 GNU 长链接名（K）直接跳过，不影响后续条目
                if (type == 'x' || type == 'g' || type == 'K') {
                    skipFully(gzip, size + padding(size));
                    continue;
                }
                if (type == 'L') {
                    pendingLongName = readLongName(gzip, size);
                    skipFully(gzip, padding(size));
                    continue;
                }

                String name;
                if (pendingLongName != null) {
                    name = pendingLongName;
                    pendingLongName = null;
                } else {
                    String baseName = readString(header, 0, 100);
                    String prefix = startsWith(header, 257, "ustar") ? readString(header, 345, 155) : "";
                    name = prefix.isEmpty() ? baseName : prefix + "/" + baseName;
                }
                Path target = extraction.resolve(name);
                if (type == '5') {
                    extraction.createDirsTracked(target);
                    skipFully(gzip, size + padding(size));
                    continue;
                }
                if (type == '0' || type == 0 || type == '7') {
                    if (target.equals(extraction.root)) {
                        throw new IOException("非法的文件条目: " + name);
                    }
                    extraction.createDirsTracked(target.getParent());
                    extraction.createdFiles.add(target);
                    try (OutputStream out = Files.newOutputStream(target)) {
                        copyExactly(gzip, out, size, name);
                    }
                    skipFully(gzip, padding(size));
                    extraction.recordBinary(target);
                    continue;
                }
                throw new IOException("不支持的 tar 条目类型: " + (char) type + " (" + name + ")");
            }
        }
    }

    private static void copyAll(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        int read;
        while ((read = in.read(buffer)) != -1) {
            if (read > 0) {
                out.write(buffer, 0, read);
            }
        }
    }

    private static void copyExactly(InputStream in, OutputStream out, long size, String name) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        long remaining = size;
        while (remaining > 0) {
            int chunk = (int) Math.min(buffer.length, remaining);
            int read = in.read(buffer, 0, chunk);
            if (read < 0) {
                throw new IOException("tar 条目数据不完整: " + name);
            }
            out.write(buffer, 0, read);
            remaining -= read;
        }
    }

    private static long padding(long size) {
        return (TAR_BLOCK_SIZE - (size % TAR_BLOCK_SIZE)) % TAR_BLOCK_SIZE;
    }

    private static boolean readFullyOrEof(InputStream in, byte[] buffer) throws IOException {
        int filled = 0;
        while (filled < buffer.length) {
            int read = in.read(buffer, filled, buffer.length - filled);
            if (read < 0) {
                if (filled == 0) {
                    return false;
                }
                throw new IOException("tar 头部数据不完整");
            }
            filled += read;
        }
        return true;
    }

    private static void skipFully(InputStream in, long bytes) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        long remaining = bytes;
        while (remaining > 0) {
            int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read < 0) {
                throw new IOException("tar 数据不完整");
            }
            remaining -= read;
        }
    }

    private static boolean isZeroBlock(byte[] block) {
        for (byte b : block) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWith(byte[] buffer, int offset, String ascii) {
        byte[] bytes = ascii.getBytes(StandardCharsets.US_ASCII);
        if (offset + bytes.length > buffer.length) {
            return false;
        }
        for (int i = 0; i < bytes.length; i++) {
            if (buffer[offset + i] != bytes[i]) {
                return false;
            }
        }
        return true;
    }

    private static String readString(byte[] buffer, int offset, int length) {
        int end = offset;
        int limit = Math.min(buffer.length, offset + length);
        while (end < limit && buffer[end] != 0) {
            end++;
        }
        return new String(buffer, offset, end - offset, StandardCharsets.UTF_8);
    }

    private static long parseTarSize(byte[] header) throws IOException {
        int offset = 124;
        int length = 12;
        // GNU base-256 编码不在最小 ustar 支持范围内
        if ((header[offset] & 0x80) != 0) {
            throw new IOException("不支持的 tar 大小编码");
        }
        long value = 0;
        boolean anyDigit = false;
        for (int i = offset; i < offset + length; i++) {
            int b = header[i] & 0xff;
            if (b == 0) {
                break;
            }
            if (b == ' ') {
                if (anyDigit) {
                    break;
                }
                continue;
            }
            if (b < '0' || b > '7') {
                throw new IOException("tar 条目大小格式非法");
            }
            if (value > (Long.MAX_VALUE >> 3)) {
                throw new IOException("tar 条目大小溢出");
            }
            value = (value << 3) + (b - '0');
            anyDigit = true;
        }
        return value;
    }

    private static String readLongName(InputStream in, long size) throws IOException {
        if (size <= 0 || size > MAX_LONG_NAME_BYTES) {
            throw new IOException("tar 长文件名长度非法: " + size);
        }
        byte[] bytes = new byte[(int) size];
        int filled = 0;
        while (filled < bytes.length) {
            int read = in.read(bytes, filled, bytes.length - filled);
            if (read < 0) {
                throw new IOException("tar 长文件名数据不完整");
            }
            filled += read;
        }
        int length = 0;
        while (length < bytes.length && bytes[length] != 0) {
            length++;
        }
        return new String(bytes, 0, length, StandardCharsets.UTF_8);
    }

    /**
     * 单次解压的状态：负责路径安全校验、创建目录/文件记录以及失败时回滚本次解压产物。
     */
    private static final class Extraction {
        final Path root;
        final List<Path> createdFiles = new ArrayList<>();
        final List<Path> createdDirs = new ArrayList<>();
        Path binaryPath;

        Extraction(Path root) {
            this.root = root;
        }

        /**
         * 把条目名解析为 root 下的安全路径：拒绝绝对路径、盘符、NUL、`..` 以及任何逃逸 root 的路径。
         */
        Path resolve(String entryName) throws IOException {
            if (entryName == null || entryName.isEmpty()) {
                throw new IOException("压缩包包含空条目名");
            }
            if (entryName.indexOf('\0') >= 0) {
                throw new IOException("拒绝解压包含非法字符的条目");
            }
            String normalized = entryName.replace('\\', '/');
            if (normalized.startsWith("/") || hasWindowsDrive(normalized)) {
                throw new IOException("拒绝解压绝对路径条目: " + entryName);
            }
            StringBuilder relative = new StringBuilder();
            for (String segment : normalized.split("/", -1)) {
                if (segment.isEmpty() || ".".equals(segment)) {
                    continue;
                }
                if ("..".equals(segment)) {
                    throw new IOException("拒绝解压包含上级目录的条目: " + entryName);
                }
                if (relative.length() > 0) {
                    relative.append('/');
                }
                relative.append(segment);
            }
            if (relative.length() == 0) {
                return root;
            }
            Path resolved = root.resolve(relative.toString()).normalize();
            if (!resolved.startsWith(root)) {
                throw new IOException("拒绝解压目录外条目: " + entryName);
            }
            return resolved;
        }

        private static boolean hasWindowsDrive(String name) {
            if (name.length() < 2 || name.charAt(1) != ':') {
                return false;
            }
            char first = name.charAt(0);
            return (first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z');
        }

        void createDirsTracked(Path dir) throws IOException {
            if (dir == null) {
                return;
            }
            if (Files.isDirectory(dir)) {
                return;
            }
            List<Path> missing = new ArrayList<>();
            Path current = dir;
            while (current != null && !Files.exists(current)) {
                missing.add(current);
                if (current.equals(root)) {
                    break;
                }
                current = current.getParent();
                if (current == null || !current.startsWith(root)) {
                    break;
                }
            }
            Files.createDirectories(dir);
            for (int i = missing.size() - 1; i >= 0; i--) {
                createdDirs.add(missing.get(i));
            }
        }

        void recordBinary(Path target) {
            if (binaryPath != null) {
                return;
            }
            Path fileName = target.getFileName();
            if (fileName == null) {
                return;
            }
            String name = fileName.toString();
            if (UNIX_BINARY_NAME.equals(name) || WINDOWS_BINARY_NAME.equals(name)) {
                binaryPath = target;
            }
        }

        void cleanup() {
            for (int i = createdFiles.size() - 1; i >= 0; i--) {
                try {
                    Files.deleteIfExists(createdFiles.get(i));
                } catch (IOException ignored) {
                    // 清理失败不影响原始异常抛出
                }
            }
            for (int i = createdDirs.size() - 1; i >= 0; i--) {
                try {
                    Files.deleteIfExists(createdDirs.get(i));
                } catch (IOException ignored) {
                    // 非空目录等清理失败不覆盖原始异常
                }
            }
        }
    }
}
