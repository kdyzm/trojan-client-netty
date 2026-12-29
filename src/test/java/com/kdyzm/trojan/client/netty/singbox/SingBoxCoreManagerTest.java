package com.kdyzm.trojan.client.netty.singbox;

import com.kdyzm.trojan.client.netty.proxy.NodeSource;
import com.kdyzm.trojan.client.netty.proxy.ProtocolType;
import com.kdyzm.trojan.client.netty.proxy.ProxyNode;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.properties.DataPaths;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * SingBoxCoreManager 单元测试：使用 fake 进程与端口探测器，不启动真实 sing-box、不依赖网络。
 */
public class SingBoxCoreManagerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private ConfigProperties properties;
    private DataPaths dataPaths;
    private Path binaryPath;
    private CoreSettingsStore settings;
    private SingBoxBinaryManager binaryManager;

    @Before
    public void setUp() throws Exception {
        Path root = tempFolder.newFolder("case").toPath();
        properties = new ConfigProperties();
        dataPaths = new DataPaths(properties, root.resolve("data").toString());
        binaryPath = root.resolve("sing-box.exe").toAbsolutePath().normalize();
        Files.write(binaryPath, "fake-binary".getBytes(StandardCharsets.UTF_8));
        binaryPath.toFile().setExecutable(true);
        settings = new CoreSettingsStore(dataPaths.coreSettingsFile());
        settings.saveBinaryPath(binaryPath.toString());
        binaryManager = new SingBoxBinaryManager(dataPaths, settings, null, null, Platform.detect(), "unused");
    }

    @Test
    public void testLaunchWritesConfigAndActivateMarksRunning() throws Exception {
        FakeProcess process = new FakeProcess(4321L);
        FakeProcessStarter starter = new FakeProcessStarter(process);
        // 首次探测返回 false，随后返回 true
        FakePortProbe probe = new FakePortProbe(false, 1);
        SingBoxCoreManager manager = newManager(starter, probe, 2000L);
        ProxyNode node = vlessNode("node-1", 8443);

        SingBoxInstance instance = manager.launch(node);

        assertNotNull(instance);
        assertTrue(instance.port() > 0);
        assertEquals(4321L, instance.pid());
        assertSame(node, instance.node());
        assertEquals(1, starter.builders.size());
        ProcessBuilder builder = starter.builders.get(0);
        assertEquals(Arrays.asList(binaryPath.toString(), "run", "-c", configFile().toString()),
                builder.command());
        assertTrue(builder.redirectErrorStream());
        assertEquals(logFile().toFile().getAbsoluteFile(),
                builder.redirectOutput().file().getAbsoluteFile());

        assertTrue(Files.isRegularFile(configFile()));
        Map<String, Object> config = parseJson(configFile());
        Map<String, Object> inbound = map(list(config.get("inbounds")).get(0));
        assertEquals("socks", inbound.get("type"));
        assertEquals(instance.port(), number(inbound.get("listen_port")));
        Map<String, Object> outbound = map(list(config.get("outbounds")).get(0));
        assertEquals("vless", outbound.get("type"));
        assertEquals("example.com", outbound.get("server"));
        assertEquals(8443, number(outbound.get("server_port")));
        assertTrue(probe.probedPorts.contains(instance.port()));

        assertEquals(CoreStatus.State.STARTING, manager.status().getState());

        manager.activate(instance);

        CoreStatus status = manager.status();
        assertEquals(CoreStatus.State.RUNNING, status.getState());
        assertEquals(Integer.valueOf(instance.port()), status.getLocalPort());
        assertNull(status.getError());
        assertEquals(Platform.detect().id(), status.getPlatformId());
        assertEquals(binaryPath.toString(), status.getBinaryPath());
        assertTrue(process.isAlive());
        assertEquals(0, process.destroyCount);
    }

    @Test
    public void testLaunchFailsAndDestroysProcessWhenPortNeverOpens() throws Exception {
        FakeProcess process = new FakeProcess(5000L);
        SingBoxCoreManager manager = newManager(new FakeProcessStarter(process),
                new FakePortProbe(true, 0), 150L);

        try {
            manager.launch(vlessNode("node-timeout", 443));
            fail("端口始终不可连接时应抛出 IOException");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
            assertFalse(expected.getMessage().trim().isEmpty());
        }

        assertFalse(process.isAlive());
        assertTrue(process.destroyCount >= 1);
        CoreStatus status = manager.status();
        assertEquals(CoreStatus.State.FAILED, status.getState());
        assertNotNull(status.getError());
    }

    @Test
    public void testActivateSecondInstanceDestroysPreviousProcess() throws Exception {
        FakeProcess first = new FakeProcess(101L);
        FakeProcess second = new FakeProcess(202L);
        FakeProcessStarter starter = new FakeProcessStarter(first, second);
        SingBoxCoreManager manager = newManager(starter, new FakePortProbe(false, 0), 2000L);

        SingBoxInstance instance1 = manager.launch(vlessNode("node-1", 443));
        manager.activate(instance1);
        assertEquals(CoreStatus.State.RUNNING, manager.status().getState());

        SingBoxInstance instance2 = manager.launch(vlessNode("node-2", 8443));
        manager.activate(instance2);

        assertFalse(first.isAlive());
        assertTrue(first.destroyCount >= 1);
        assertTrue(second.isAlive());
        assertEquals(0, second.destroyCount);

        CoreStatus status = manager.status();
        assertEquals(CoreStatus.State.RUNNING, status.getState());
        assertEquals(Integer.valueOf(instance2.port()), status.getLocalPort());
        assertNull(status.getError());

        Map<String, Object> outbound = map(list(parseJson(configFile()).get("outbounds")).get(0));
        assertEquals(8443, number(outbound.get("server_port")));
    }

    @Test
    public void testStopCurrentAndCloseSemantics() throws Exception {
        FakeProcess first = new FakeProcess(11L);
        FakeProcess second = new FakeProcess(22L);
        FakeProcessStarter starter = new FakeProcessStarter(first, second);
        SingBoxCoreManager manager = newManager(starter, new FakePortProbe(false, 0), 2000L);

        SingBoxInstance instance1 = manager.launch(vlessNode("node-1", 443));
        manager.activate(instance1);

        manager.stopCurrent();

        assertFalse(first.isAlive());
        assertTrue(first.destroyCount >= 1);
        assertEquals(CoreStatus.State.STOPPED, manager.status().getState());

        SingBoxInstance instance2 = manager.launch(vlessNode("node-2", 443));
        manager.activate(instance2);
        assertEquals(CoreStatus.State.RUNNING, manager.status().getState());

        manager.close();

        assertFalse(second.isAlive());
        assertTrue(second.destroyCount >= 1);
        assertEquals(CoreStatus.State.NOT_REQUIRED, manager.status().getState());
    }

    @Test
    public void testDiscardPendingInstanceStopsOnlyThatProcessAndKeepsCurrent() throws Exception {
        FakeProcess first = new FakeProcess(31L);
        FakeProcess second = new FakeProcess(32L);
        FakeProcessStarter starter = new FakeProcessStarter(first, second);
        SingBoxCoreManager manager = newManager(starter, new FakePortProbe(false, 0), 2000L);

        SingBoxInstance instance1 = manager.launch(vlessNode("node-1", 443));
        manager.activate(instance1);
        SingBoxInstance instance2 = manager.launch(vlessNode("node-2", 8443));

        manager.discard(instance2);

        assertFalse("被丢弃的未激活实例进程应被停止", second.isAlive());
        assertTrue(second.destroyCount >= 1);
        assertTrue("旧当前实例进程不应被影响", first.isAlive());
        assertEquals(0, first.destroyCount);
        assertEquals(CoreStatus.State.RUNNING, manager.status().getState());
        assertEquals(Integer.valueOf(instance1.port()), manager.status().getLocalPort());

        try {
            manager.activate(instance2);
            fail("已丢弃实例应不再是 pending 实例");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("未知"));
        }
        assertEquals(CoreStatus.State.RUNNING, manager.status().getState());
        assertEquals(Integer.valueOf(instance1.port()), manager.status().getLocalPort());
        assertTrue(first.isAlive());
    }

    @Test
    public void testDiscardCurrentInstanceStopsItAndMarksStopped() throws Exception {
        FakeProcess first = new FakeProcess(41L);
        SingBoxCoreManager manager = newManager(new FakeProcessStarter(first),
                new FakePortProbe(false, 0), 2000L);
        SingBoxInstance instance = manager.launch(vlessNode("node-1", 443));
        manager.activate(instance);

        manager.discard(instance);

        assertFalse(first.isAlive());
        assertTrue(first.destroyCount >= 1);
        assertEquals(CoreStatus.State.STOPPED, manager.status().getState());
        assertNull(manager.status().getLocalPort());

        //重复丢弃应安全无副作用
        manager.discard(instance);
        assertEquals(CoreStatus.State.STOPPED, manager.status().getState());
    }

    @Test
    public void testDiscardPendingWithoutCurrentMarksStopped() throws Exception {
        FakeProcess process = new FakeProcess(51L);
        SingBoxCoreManager manager = newManager(new FakeProcessStarter(process),
                new FakePortProbe(false, 0), 2000L);
        SingBoxInstance instance = manager.launch(vlessNode("node-1", 443));
        assertEquals(CoreStatus.State.STARTING, manager.status().getState());

        manager.discard(instance);

        assertFalse(process.isAlive());
        assertTrue(process.destroyCount >= 1);
        assertEquals(CoreStatus.State.STOPPED, manager.status().getState());
    }

    @Test
    public void testProcessStarterFailurePropagatesAndMarksFailed() throws Exception {
        FakeProcessStarter starter = new FakeProcessStarter();
        starter.failure = new IOException("boom-start");
        SingBoxCoreManager manager = newManager(starter, new FakePortProbe(false, 0), 2000L);

        try {
            manager.launch(vlessNode("node-fail", 443));
            fail("进程启动失败时应抛出 IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("boom-start"));
        }

        CoreStatus status = manager.status();
        assertEquals(CoreStatus.State.FAILED, status.getState());
        assertNotNull(status.getError());
        assertTrue(status.getError().contains("boom-start"));
    }

    @Test
    public void testMissingBinaryFailsLaunchWithReason() throws Exception {
        Path otherRoot = tempFolder.newFolder("missing-binary").toPath();
        DataPaths otherPaths = new DataPaths(new ConfigProperties(), otherRoot.resolve("data").toString());
        CoreSettingsStore emptySettings = new CoreSettingsStore(otherPaths.coreSettingsFile());
        SingBoxBinaryManager missingManager = new SingBoxBinaryManager(otherPaths, emptySettings,
                null, null, Platform.detect(), "unused");
        FakeProcessStarter starter = new FakeProcessStarter();
        SingBoxCoreManager manager = new SingBoxCoreManager(otherPaths, missingManager,
                new ConfigProperties(), starter, new FakePortProbe(false, 0), 500L);

        try {
            manager.launch(vlessNode("node-missing", 443));
            fail("内核二进制缺失时应抛出 IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("未配置 sing-box 内核下载器"));
        }

        assertEquals(CoreStatus.State.FAILED, manager.status().getState());
        assertTrue(manager.status().getError().contains("未配置 sing-box 内核下载器"));
        assertTrue(starter.builders.isEmpty());
    }

    @Test
    public void testPostStartCrashDetectedAsFailedWithExitCodeOnce() throws Exception {
        FakeProcess process = new FakeProcess(61L);
        SingBoxCoreManager manager = newManager(new FakeProcessStarter(process),
                new FakePortProbe(false, 0), 2000L);
        SingBoxInstance instance = manager.launch(vlessNode("node-1", 443));
        manager.activate(instance);
        assertEquals(CoreStatus.State.RUNNING, manager.status().getState());

        process.crash(1);

        CoreStatus crashed = manager.status();
        assertEquals(CoreStatus.State.FAILED, crashed.getState());
        assertTrue("状态错误应包含退出码，实际为: " + crashed.getError(),
                crashed.getError().contains("exitCode=1"));
        assertNull(crashed.getLocalPort());
        assertEquals(binaryPath.toString(), crashed.getBinaryPath());
        //重复查询不重复发布（返回同一快照对象，避免状态轮询重复记录日志）
        assertSame(crashed, manager.status());
        assertEquals(CoreStatus.State.FAILED, manager.status().getState());
    }

    @Test
    public void testFailedLaunchAfterCurrentProcessDiedDoesNotResurrectRunning() throws Exception {
        FakeProcess process = new FakeProcess(71L);
        FakeProcessStarter starter = new FakeProcessStarter(process);
        SingBoxCoreManager manager = newManager(starter, new FakePortProbe(false, 0), 2000L);
        SingBoxInstance instance = manager.launch(vlessNode("node-1", 443));
        manager.activate(instance);
        assertEquals(CoreStatus.State.RUNNING, manager.status().getState());

        //进程退出后尚未查询状态时再次 launch 且失败，不应恢复 RUNNING
        process.crash(2);
        starter.failure = new IOException("boom-after-crash");
        try {
            manager.launch(vlessNode("node-2", 443));
            fail("后续启动失败应抛出 IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("boom-after-crash"));
        }

        CoreStatus status = manager.status();
        assertEquals(CoreStatus.State.FAILED, status.getState());
        assertNull(status.getLocalPort());
        assertNotNull(status.getError());
        assertTrue(status.getError().contains("boom-after-crash"));
    }

    @Test
    public void testInvalidNodeRejectedBeforeEnsureAvailable() throws Exception {
        CountingBinaryManager countingManager = new CountingBinaryManager(dataPaths, settings);
        SingBoxCoreManager manager = new SingBoxCoreManager(dataPaths, countingManager, properties,
                new FakeProcessStarter(), new FakePortProbe(false, 0), 2000L);
        ProxyNode invalidPin = ProxyNode.builder()
                .id("bad-hy2")
                .name("bad-hy2")
                .protocol(ProtocolType.HYSTERIA2)
                .server("example.com")
                .port(443)
                .source(NodeSource.MANUAL)
                .password("secret")
                .pinSha256("not-64-hex")
                .build();

        try {
            manager.launch(invalidPin);
            fail("非法节点应在下载内核前被拒绝");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("pinSHA256"));
        }
        assertEquals("非法节点不应触发 ensureAvailable", 0, countingManager.ensureCalls);
        assertEquals(CoreStatus.State.FAILED, manager.status().getState());

        ProxyNode invalidFlow = vlessNode("bad-flow", 443).toBuilder()
                .security("none")
                .flow("xtls-rprx-vision")
                .build();
        try {
            manager.launch(invalidFlow);
            fail("flow 与 security 冲突应在下载内核前被拒绝");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("flow"));
        }
        assertEquals("非法节点不应触发 ensureAvailable", 0, countingManager.ensureCalls);
        assertEquals(CoreStatus.State.FAILED, manager.status().getState());
    }

    private SingBoxCoreManager newManager(FakeProcessStarter starter, FakePortProbe probe, long timeoutMillis) {
        return new SingBoxCoreManager(dataPaths, binaryManager, properties, starter, probe, timeoutMillis);
    }

    private Path configFile() {
        return dataPaths.coreDir().resolve("sing-box").resolve("config.json");
    }

    private Path logFile() {
        return dataPaths.coreDir().resolve("sing-box").resolve("sing-box.log");
    }

    private static ProxyNode vlessNode(String id, int port) {
        return ProxyNode.builder()
                .id(id)
                .name(id)
                .protocol(ProtocolType.VLESS)
                .server("example.com")
                .port(port)
                .source(NodeSource.MANUAL)
                .uuid("11111111-2222-3333-4444-555555555555")
                .security("tls")
                .transport("tcp")
                .sni("example.com")
                .build();
    }

    private static Map<String, Object> parseJson(Path file) throws IOException {
        String json = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        Object loaded = new Yaml(new SafeConstructor()).load(json);
        assertTrue("配置应为 JSON 对象", loaded instanceof Map);
        return map(loaded);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        assertTrue("期望 Map，实际: " + value, value instanceof Map);
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        assertTrue("期望 List，实际: " + value, value instanceof List);
        return (List<Object>) value;
    }

    private static int number(Object value) {
        assertTrue("期望 Number，实际: " + value, value instanceof Number);
        return ((Number) value).intValue();
    }

    /** 测试用假进程：可控制存活状态并记录 destroy 调用。 */
    private static final class FakeProcess extends Process {

        private final long pid;
        private volatile boolean alive = true;
        private volatile int exitCode;
        private volatile int destroyCount;
        private volatile int destroyForciblyCount;

        private FakeProcess(long pid) {
            this.pid = pid;
        }

        private void crash(int code) {
            this.exitCode = code;
            this.alive = false;
        }

        /** 供管理器通过反射读取 pid（Java 8 的 Process 没有 pid() 方法） */
        public long pid() {
            return pid;
        }

        @Override
        public OutputStream getOutputStream() {
            return new ByteArrayOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor() {
            return 0;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) {
            return true;
        }

        @Override
        public int exitValue() {
            if (alive) {
                throw new IllegalThreadStateException("进程仍存活");
            }
            return exitCode;
        }

        @Override
        public void destroy() {
            destroyCount++;
            alive = false;
        }

        @Override
        public Process destroyForcibly() {
            destroyForciblyCount++;
            destroyCount++;
            alive = false;
            return this;
        }

        @Override
        public boolean isAlive() {
            return alive;
        }
    }

    /** 测试用进程启动器：记录 ProcessBuilder，可返回按顺序预置的假进程或抛出异常。 */
    private static final class FakeProcessStarter implements ProcessStarter {

        private final List<Process> processes = new ArrayList<>();
        private int nextIndex;
        private IOException failure;
        private final List<ProcessBuilder> builders = new ArrayList<>();

        private FakeProcessStarter(Process... processes) {
            this.processes.addAll(Arrays.asList(processes));
        }

        @Override
        public Process start(ProcessBuilder builder) throws IOException {
            builders.add(builder);
            if (failure != null) {
                throw failure;
            }
            if (nextIndex < processes.size()) {
                return processes.get(nextIndex++);
            }
            return new FakeProcess(9000L + builders.size());
        }
    }

    /** 测试用端口探测器：可配置持续失败或先失败若干次后成功。 */
    private static final class FakePortProbe implements PortProbe {

        private final boolean alwaysFail;
        private int failuresRemaining;
        private final List<Integer> probedPorts = new ArrayList<>();

        private FakePortProbe(boolean alwaysFail, int failuresBeforeOpen) {
            this.alwaysFail = alwaysFail;
            this.failuresRemaining = failuresBeforeOpen;
        }

        @Override
        public boolean isOpen(int port) {
            probedPorts.add(port);
            if (alwaysFail) {
                return false;
            }
            if (failuresRemaining > 0) {
                failuresRemaining--;
                return false;
            }
            return true;
        }
    }

    /** 记录 ensureAvailable 调用次数的内核管理器替身。 */
    private static final class CountingBinaryManager extends SingBoxBinaryManager {

        private int ensureCalls;

        private CountingBinaryManager(DataPaths dataPaths, CoreSettingsStore settings) {
            super(dataPaths, settings, null, null, Platform.detect(), "unused");
        }

        @Override
        public Path ensureAvailable() throws IOException {
            ensureCalls++;
            return super.ensureAvailable();
        }
    }
}
