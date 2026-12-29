package com.kdyzm.trojan.client.netty.singbox;

import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.properties.DataPaths;
import com.kdyzm.trojan.client.netty.proxy.ProtocolValidator;
import com.kdyzm.trojan.client.netty.proxy.ProxyNode;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * sing-box 内核进程管理器：负责空闲端口分配、配置写入、进程启动、端口就绪探测与实例切换。
 * launch/activate/stopCurrent 串行化（synchronized），状态通过不可变 CoreStatus 快照对外发布。
 * 日志只记录内核路径/端口/节点 id，不输出节点密码、UUID 或完整配置内容。
 */
@Slf4j
public class SingBoxCoreManager implements SingBoxRuntime, AutoCloseable {

    /** 默认启动就绪超时（毫秒） */
    public static final long DEFAULT_LAUNCH_TIMEOUT_MILLIS = 8000L;

    private static final long STOP_WAIT_MILLIS = 2000L;
    private static final long PROBE_POLL_INTERVAL_MILLIS = 50L;
    private static final long MAX_LOG_BYTES = 5L * 1024 * 1024;
    private static final int LOG_TAIL_BYTES = 2000;
    private static final int STATUS_ERROR_MAX_LENGTH = 200;

    private static final String RUNTIME_DIR_NAME = "sing-box";
    private static final String CONFIG_FILE_NAME = "config.json";
    private static final String LOG_FILE_NAME = "sing-box.log";

    private final DataPaths dataPaths;
    private final SingBoxBinaryManager binaryManager;
    private final ProcessStarter processStarter;
    private final PortProbe portProbe;
    private final long timeoutMillis;
    private final SingBoxConfigBuilder configBuilder = new SingBoxConfigBuilder();
    private final Map<SingBoxInstance, Process> pendingProcesses = new IdentityHashMap<>();

    private final String platformId;
    private volatile String binaryPath;
    private volatile String version;
    private volatile CoreStatus status;

    private SingBoxInstance currentInstance;
    private Process currentProcess;

    private volatile String cachedVersionPath;
    private volatile String cachedVersion;

    public SingBoxCoreManager(DataPaths dataPaths, SingBoxBinaryManager binaryManager,
                              ConfigProperties properties, ProcessStarter processStarter) {
        this(dataPaths, binaryManager, properties, processStarter, PortProbe.defaultProbe(),
                DEFAULT_LAUNCH_TIMEOUT_MILLIS);
    }

    /** 测试/内部用：可注入端口探测器与启动超时 */
    SingBoxCoreManager(DataPaths dataPaths, SingBoxBinaryManager binaryManager, ConfigProperties properties,
                       ProcessStarter processStarter, PortProbe portProbe, long timeoutMillis) {
        if (dataPaths == null) {
            throw new IllegalArgumentException("数据目录不能为空");
        }
        if (binaryManager == null) {
            throw new IllegalArgumentException("内核管理器不能为空");
        }
        this.dataPaths = dataPaths;
        this.binaryManager = binaryManager;
        this.processStarter = processStarter == null ? ProcessBuilder::start : processStarter;
        this.portProbe = portProbe == null ? PortProbe.defaultProbe() : portProbe;
        this.timeoutMillis = timeoutMillis > 0 ? timeoutMillis : DEFAULT_LAUNCH_TIMEOUT_MILLIS;
        this.platformId = detectPlatformId();
        this.binaryPath = resolveBinaryPathQuietly();
        this.status = new CoreStatus(CoreStatus.State.STOPPED, platformId, binaryPath, null, null, null);
    }

    @Override
    public synchronized SingBoxInstance launch(ProxyNode node) throws IOException {
        if (node == null) {
            throw new IllegalArgumentException("节点不能为空");
        }
        detectUnexpectedExitIfNeeded();

        //先校验节点并生成配置，再解析/下载内核，避免非法节点触发内核下载
        try {
            ProtocolValidator.validate(node);
        } catch (IllegalArgumentException e) {
            throw configFailure(e);
        }

        int port;
        try {
            port = allocateFreePort();
        } catch (IOException e) {
            String message = "分配 sing-box 本地端口失败: " + e.getMessage();
            markLaunchFailure(message);
            throw new IOException(message, e);
        }

        String configJson;
        try {
            configJson = configBuilder.build(node, port);
        } catch (IllegalArgumentException e) {
            throw configFailure(e);
        }

        Path binary;
        try {
            binary = binaryManager.ensureAvailable();
        } catch (IOException e) {
            String message = "sing-box 内核不可用: " + e.getMessage();
            markLaunchFailure(message);
            log.error("启动 sing-box 失败: {}", message);
            throw new IOException(message, e);
        }
        if (binary == null) {
            String message = "sing-box 内核不可用: 未解析到可执行文件";
            markLaunchFailure(message);
            throw new IOException(message);
        }
        this.binaryPath = binary.toString();
        this.version = resolveVersion(binary);
        if (currentInstance == null) {
            publish(CoreStatus.State.STARTING, null, null);
        }

        Path runtimeDir = dataPaths.coreDir().resolve(RUNTIME_DIR_NAME);
        Path configFile = runtimeDir.resolve(CONFIG_FILE_NAME);
        Path logFile = currentLogFile();
        try {
            Files.createDirectories(runtimeDir);
            rotateLogIfNeeded(logFile);
            Files.write(configFile, configJson.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            String message = "写入 sing-box 配置失败: " + e.getMessage();
            markLaunchFailure(message);
            throw new IOException(message, e);
        }

        ProcessBuilder builder = new ProcessBuilder(binary.toString(), "run", "-c", configFile.toString());
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
        Process process;
        try {
            process = processStarter.start(builder);
        } catch (IOException e) {
            String message = "启动 sing-box 进程失败: " + e.getMessage();
            markLaunchFailure(message);
            log.error("启动 sing-box 失败: 节点={}, {}", node.getId(), message);
            throw new IOException(message, e);
        }
        if (process == null) {
            String message = "启动 sing-box 进程失败: 未返回进程";
            markLaunchFailure(message);
            throw new IOException(message);
        }

        try {
            awaitReady(process, port, logFile);
        } catch (IOException e) {
            stopQuietly(process);
            markLaunchFailure(e.getMessage());
            log.error("sing-box 启动失败: 节点={}, {}", node.getId(), e.getMessage());
            throw e;
        }

        SingBoxInstance instance = new SingBoxInstance(port, processPid(process), node);
        pendingProcesses.put(instance, process);
        log.info("sing-box 实例已启动: 节点={}, port={}, pid={}", node.getId(), port, instance.pid());
        return instance;
    }

    private IllegalArgumentException configFailure(IllegalArgumentException cause) {
        String message = "生成 sing-box 配置失败: " + cause.getMessage();
        markLaunchFailure(message);
        return new IllegalArgumentException(message, cause);
    }

    @Override
    public synchronized void activate(SingBoxInstance instance) {
        if (instance == null) {
            throw new IllegalArgumentException("sing-box 实例不能为空");
        }
        detectUnexpectedExitIfNeeded();
        if (instance == currentInstance) {
            publish(CoreStatus.State.RUNNING, null, instance.port());
            return;
        }
        Process process = pendingProcesses.remove(instance);
        if (process == null) {
            throw new IllegalArgumentException("未知的 sing-box 实例");
        }
        if (currentProcess != null && currentProcess != process) {
            stopQuietly(currentProcess);
        }
        currentInstance = instance;
        currentProcess = process;
        publish(CoreStatus.State.RUNNING, null, instance.port());
        log.info("sing-box 内核已激活: port={}, pid={}", instance.port(), instance.pid());
    }

    @Override
    public synchronized void stopCurrent() {
        if (currentProcess != null) {
            stopQuietly(currentProcess);
        }
        currentProcess = null;
        currentInstance = null;
        publish(CoreStatus.State.STOPPED, null, null);
    }

    @Override
    public synchronized void discard(SingBoxInstance instance) {
        if (instance == null) {
            return;
        }
        Process pending = pendingProcesses.remove(instance);
        if (pending != null) {
            stopQuietly(pending);
            //丢弃未激活实例时不得影响旧 current；若尚无 current，则 STARTING 状态回退为 STOPPED
            if (currentInstance == null) {
                publish(CoreStatus.State.STOPPED, null, null);
            }
            log.info("已停止并丢弃未激活的 sing-box 实例: port={}, pid={}", instance.port(), instance.pid());
            return;
        }
        if (instance == currentInstance) {
            stopQuietly(currentProcess);
            currentProcess = null;
            currentInstance = null;
            publish(CoreStatus.State.STOPPED, null, null);
            log.info("已停止并丢弃当前 sing-box 实例: port={}, pid={}", instance.port(), instance.pid());
        }
    }

    @Override
    public synchronized void close() {
        if (currentProcess != null) {
            stopQuietly(currentProcess);
        }
        currentProcess = null;
        currentInstance = null;
        for (Process pending : new ArrayList<>(pendingProcesses.values())) {
            stopQuietly(pending);
        }
        pendingProcesses.clear();
        publish(CoreStatus.State.NOT_REQUIRED, null, null);
    }

    @Override
    public synchronized CoreStatus status() {
        //检查当前已激活进程是否已退出，避免崩溃后状态长期停留在 RUNNING
        detectUnexpectedExitIfNeeded();
        return status;
    }

    /**
     * 启动失败时的状态处理：若仍有当前实例在运行则保持 RUNNING（不覆盖当前状态），否则置 FAILED。
     */
    private void markLaunchFailure(String message) {
        detectUnexpectedExitIfNeeded();
        if (currentInstance != null && currentProcess != null && currentProcess.isAlive()) {
            publish(CoreStatus.State.RUNNING, null, currentInstance.port());
        } else {
            publish(CoreStatus.State.FAILED, message, null);
        }
    }

    /**
     * 检测当前已激活进程是否已退出：首次发现时发布 FAILED（含退出码与脱敏后的日志尾部）并清理当前实例，
     * 之后重复调用不再重复发布或打印日志，避免状态轮询刷屏。
     */
    private void detectUnexpectedExitIfNeeded() {
        Process process = currentProcess;
        if (process == null || process.isAlive()) {
            return;
        }
        String message = unexpectedExitMessage(process);
        currentProcess = null;
        currentInstance = null;
        publish(CoreStatus.State.FAILED, message, null);
        log.error("sing-box 内核进程意外退出: {}", message);
    }

    private String unexpectedExitMessage(Process process) {
        String base = "sing-box 进程已退出（exitCode=" + safeExitValue(process) + "）";
        String tail = sanitizeForStatus(logTail(currentLogFile()));
        if (tail.isEmpty() || "（无日志）".equals(tail)) {
            return base;
        }
        return base + ": " + tail;
    }

    /**
     * 状态错误信息脱敏：合并换行/空白为单行并限制长度，避免把完整日志或异常文本直接暴露在状态条中。
     */
    private static String sanitizeForStatus(String text) {
        if (text == null) {
            return "";
        }
        String normalized = text.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (normalized.length() > STATUS_ERROR_MAX_LENGTH) {
            normalized = normalized.substring(0, STATUS_ERROR_MAX_LENGTH) + "...";
        }
        return normalized;
    }

    private Path currentLogFile() {
        return dataPaths.coreDir().resolve(RUNTIME_DIR_NAME).resolve(LOG_FILE_NAME);
    }

    private void publish(CoreStatus.State state, String error, Integer localPort) {
        this.status = new CoreStatus(state, platformId, binaryPath, version, error, localPort);
    }

    private void awaitReady(Process process, int port, Path logFile) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (true) {
            if (!process.isAlive()) {
                throw new IOException("sing-box 进程已退出（exitCode=" + safeExitValue(process)
                        + "）: " + logTail(logFile));
            }
            if (portProbe.isOpen(port)) {
                return;
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                throw new IOException("等待 sing-box 本地端口就绪超时（" + timeoutMillis + "ms，端口 "
                        + port + "）: " + logTail(logFile));
            }
            try {
                Thread.sleep(Math.min(PROBE_POLL_INTERVAL_MILLIS, remaining));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("等待 sing-box 启动被中断", e);
            }
        }
    }

    private void stopQuietly(Process process) {
        if (process == null) {
            return;
        }
        try {
            if (process.isAlive()) {
                process.destroy();
                if (!process.waitFor(STOP_WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(STOP_WAIT_MILLIS, TimeUnit.MILLISECONDS);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            try {
                process.destroyForcibly();
            } catch (RuntimeException ignored) {
                // 忽略强制销毁失败
            }
        } catch (RuntimeException e) {
            log.debug("停止 sing-box 进程异常: {}", e.getMessage());
        }
    }

    private static int allocateFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    private void rotateLogIfNeeded(Path logFile) {
        try {
            if (Files.isRegularFile(logFile) && Files.size(logFile) > MAX_LOG_BYTES) {
                try (java.io.OutputStream ignored = Files.newOutputStream(logFile,
                        StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                    // 截断超过上限的历史日志
                }
                log.info("sing-box 日志超过 {} 字节，已截断: {}", MAX_LOG_BYTES, logFile);
            }
        } catch (IOException e) {
            log.warn("检查/截断 sing-box 日志失败: {}", e.getMessage());
        }
    }

    private String resolveVersion(Path binary) {
        String key = binary.toAbsolutePath().normalize().toString();
        if (key.equals(cachedVersionPath)) {
            return cachedVersion;
        }
        String resolved = null;
        try {
            resolved = binaryManager.version();
        } catch (RuntimeException e) {
            log.debug("读取 sing-box 版本失败: {}", e.getMessage());
        }
        cachedVersionPath = key;
        cachedVersion = resolved;
        return resolved;
    }

    private String resolveBinaryPathQuietly() {
        try {
            Path resolved = binaryManager.resolve();
            return resolved == null ? null : resolved.toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String detectPlatformId() {
        try {
            return Platform.detect().id();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static int safeExitValue(Process process) {
        try {
            return process.exitValue();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static String logTail(Path logFile) {
        if (logFile == null || !Files.isRegularFile(logFile)) {
            return "（无日志）";
        }
        try {
            long size = Files.size(logFile);
            long start = Math.max(0L, size - LOG_TAIL_BYTES);
            byte[] bytes;
            try (RandomAccessFile raf = new RandomAccessFile(logFile.toFile(), "r")) {
                raf.seek(start);
                bytes = new byte[(int) (size - start)];
                raf.readFully(bytes);
            }
            String text = new String(bytes, StandardCharsets.UTF_8).trim();
            return text.isEmpty() ? "（无日志）" : text;
        } catch (IOException e) {
            return "（读取日志失败: " + e.getMessage() + "）";
        }
    }

    /**
     * 读取进程 pid：Java 9+ 通过 Process.pid()，Java 8 回退到实现类 pid 字段/方法。
     */
    private static long processPid(Process process) {
        try {
            Method method = process.getClass().getMethod("pid");
            Object value = method.invoke(process);
            if (value instanceof Number) {
                return ((Number) value).longValue();
            }
        } catch (Exception ignored) {
            // 继续尝试其他方式
        }
        Class<?> type = process.getClass();
        while (type != null && type != Object.class) {
            try {
                Field field = type.getDeclaredField("pid");
                field.setAccessible(true);
                Object value = field.get(process);
                if (value instanceof Number) {
                    return ((Number) value).longValue();
                }
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
                continue;
            } catch (Exception ignored) {
                break;
            }
            break;
        }
        return -1L;
    }
}
