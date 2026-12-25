package com.kdyzm.trojan.client.netty.monitor;

import io.netty.buffer.PooledByteBufAllocator;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ClassLoadingMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * JVM 指标常驻采样器：每 1 秒读取一次 JMX，写入 3600 槽环形缓冲（覆盖 1 小时），
 * 并维护启动至今的堆/线程/CPU 峰值。数据只在内存中，JVM 重启归零。
 */
@Slf4j
@Component
public class JvmMetricsCollector {

    public static final long SAMPLE_INTERVAL_MILLIS = 1000L;
    static final int CAPACITY = 3600;

    private final long startedAtMillis = System.currentTimeMillis();
    private final JvmSample[] samples = new JvmSample[CAPACITY];
    private final Object lock = new Object();

    private int nextSlot;
    private int size;
    private volatile JvmSample latest;
    private volatile long peakHeapUsed;
    private volatile int peakThreadCount;
    private volatile double peakProcessCpu = -1;
    private ScheduledExecutorService scheduler;
    private boolean warned;

    @PostConstruct
    public synchronized void start() {
        if (scheduler != null) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "jvm-metrics-sampler");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleAtFixedRate(this::safeSample, 0L, SAMPLE_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    public synchronized void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    private void safeSample() {
        try {
            addSample(sampleOnce());
        } catch (RuntimeException e) {
            if (!warned) {
                warned = true;
                log.warn("JVM 指标采样失败，后续将跳过异常项: {}", e.getMessage());
            }
        }
    }

    void addSample(JvmSample sample) {
        if (sample == null) {
            return;
        }
        synchronized (lock) {
            samples[nextSlot] = sample;
            nextSlot = (nextSlot + 1) % CAPACITY;
            if (size < CAPACITY) {
                size++;
            }
        }
        latest = sample;
        if (sample.getHeapUsed() > peakHeapUsed) {
            peakHeapUsed = sample.getHeapUsed();
        }
        if (sample.getThreadCount() > peakThreadCount) {
            peakThreadCount = sample.getThreadCount();
        }
        if (sample.getProcessCpu() > peakProcessCpu) {
            peakProcessCpu = sample.getProcessCpu();
        }
    }

    public int sampleCount() {
        synchronized (lock) {
            return size;
        }
    }

    /**
     * 在锁内直接截取窗口内样本（按时间正序），避免每次请求复制全部 3600 个样本。
     * 窗口起点对齐到降采样桶边界，保证最左侧桶在被移出窗口前样本完整、平均值不变；
     * 缓冲为空时以 now 作为端点。
     */
    private WindowSnapshot snapshotWindow(long durationMillis, long stepMillis, long now) {
        synchronized (lock) {
            if (size == 0) {
                return new WindowSnapshot(now, Collections.<JvmSample>emptyList());
            }
            JvmSample last = samples[(nextSlot - 1 + CAPACITY) % CAPACITY];
            long end = last.getTimestampMillis();
            long cutoff = Math.floorDiv(end - durationMillis, stepMillis) * stepMillis;
            List<JvmSample> result = new ArrayList<>();
            int start = (nextSlot - size + CAPACITY) % CAPACITY;
            for (int i = 0; i < size; i++) {
                JvmSample sample = samples[(start + i) % CAPACITY];
                if (sample.getTimestampMillis() >= cutoff) {
                    result.add(sample);
                }
            }
            return new WindowSnapshot(end, result);
        }
    }

    private static final class WindowSnapshot {
        private final long endMillis;
        private final List<JvmSample> samples;

        private WindowSnapshot(long endMillis, List<JvmSample> samples) {
            this.endMillis = endMillis;
            this.samples = samples;
        }
    }

    public JvmSample latest() {
        return latest;
    }

    public long startedAtMillis() {
        return startedAtMillis;
    }

    public long peakHeapUsed() {
        return peakHeapUsed;
    }

    public int peakThreadCount() {
        return peakThreadCount;
    }

    public double peakProcessCpu() {
        return peakProcessCpu;
    }

    public JvmSample sampleOnce() {
        MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = memory.getHeapMemoryUsage();
        MemoryUsage nonHeap = memory.getNonHeapMemoryUsage();
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        ClassLoadingMXBean classes = ManagementFactory.getClassLoadingMXBean();
        GcSnapshot gc = readGc();
        Buffers buffers = readBuffers();
        OsSnapshot os = readOs();
        return JvmSample.builder()
                .timestampMillis(System.currentTimeMillis())
                .heapUsed(heap.getUsed()).heapCommitted(heap.getCommitted()).heapMax(heap.getMax())
                .nonHeapUsed(nonHeap.getUsed()).nonHeapCommitted(nonHeap.getCommitted())
                .processCpu(os.processCpu).systemCpu(os.systemCpu)
                .threadCount(threads.getThreadCount())
                .daemonThreadCount(threads.getDaemonThreadCount())
                .loadedClasses(classes.getTotalLoadedClassCount())
                .unloadedClasses(classes.getUnloadedClassCount())
                .gcCount(gc.count).gcTimeMillis(gc.timeMillis).gcCollectors(gc.collectors)
                .directBufferUsed(buffers.direct).mappedBufferUsed(buffers.mapped)
                .nettyDirectUsed(buffers.nettyDirect).nettyHeapUsed(buffers.nettyHeap)
                .loadAverage(os.loadAverage)
                .freePhysical(os.freePhysical).totalPhysical(os.totalPhysical)
                .freeSwap(os.freeSwap).totalSwap(os.totalSwap)
                .openFds(os.openFds).maxFds(os.maxFds)
                .pools(readPools())
                .build();
    }

    private GcSnapshot readGc() {
        long count = 0;
        long time = 0;
        List<JvmGcCollector> collectors = new ArrayList<>();
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long rawCount = bean.getCollectionCount();
            long rawTime = bean.getCollectionTime();
            if (rawCount < 0 && rawTime < 0) {
                continue;
            }
            long c = Math.max(0L, rawCount);
            long t = Math.max(0L, rawTime);
            count += c;
            time += t;
            collectors.add(new JvmGcCollector(bean.getName(), c, t));
        }
        return new GcSnapshot(count, time, Collections.unmodifiableList(collectors));
    }

    private List<JvmMemoryPool> readPools() {
        List<JvmMemoryPool> pools = new ArrayList<>();
        for (MemoryPoolMXBean bean : ManagementFactory.getMemoryPoolMXBeans()) {
            MemoryUsage usage = bean.getUsage();
            if (usage == null) {
                pools.add(new JvmMemoryPool(bean.getName(), -1, -1, -1));
            } else {
                pools.add(new JvmMemoryPool(bean.getName(), usage.getUsed(),
                        usage.getCommitted(), usage.getMax()));
            }
        }
        return Collections.unmodifiableList(pools);
    }

    private Buffers readBuffers() {
        long direct = 0;
        long mapped = 0;
        for (BufferPoolMXBean bean : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
            if ("direct".equalsIgnoreCase(bean.getName())) {
                direct += Math.max(0L, bean.getMemoryUsed());
            } else if ("mapped".equalsIgnoreCase(bean.getName())) {
                mapped += Math.max(0L, bean.getMemoryUsed());
            }
        }
        long nettyDirect = -1;
        long nettyHeap = -1;
        try {
            nettyDirect = PooledByteBufAllocator.DEFAULT.metric().usedDirectMemory();
            nettyHeap = PooledByteBufAllocator.DEFAULT.metric().usedHeapMemory();
        } catch (RuntimeException ignored) {
            //分配器不可用时保持 -1
        }
        return new Buffers(direct, mapped, nettyDirect, nettyHeap);
    }

    private OsSnapshot readOs() {
        double loadAverage = -1;
        double processCpu = -1;
        double systemCpu = -1;
        long freePhysical = -1;
        long totalPhysical = -1;
        long freeSwap = -1;
        long totalSwap = -1;
        long openFds = -1;
        long maxFds = -1;
        java.lang.management.OperatingSystemMXBean base = ManagementFactory.getOperatingSystemMXBean();
        loadAverage = base.getSystemLoadAverage();
        if (base instanceof com.sun.management.OperatingSystemMXBean) {
            com.sun.management.OperatingSystemMXBean sun = (com.sun.management.OperatingSystemMXBean) base;
            processCpu = percent(sun.getProcessCpuLoad());
            systemCpu = percent(sun.getSystemCpuLoad());
            freePhysical = sun.getFreePhysicalMemorySize();
            totalPhysical = sun.getTotalPhysicalMemorySize();
            freeSwap = sun.getFreeSwapSpaceSize();
            totalSwap = sun.getTotalSwapSpaceSize();
            try {
                if (sun instanceof com.sun.management.UnixOperatingSystemMXBean) {
                    com.sun.management.UnixOperatingSystemMXBean unix =
                            (com.sun.management.UnixOperatingSystemMXBean) sun;
                    openFds = unix.getOpenFileDescriptorCount();
                    maxFds = unix.getMaxFileDescriptorCount();
                }
            } catch (RuntimeException ignored) {
                //部分平台不支持文件描述符统计
            }
        }
        return new OsSnapshot(processCpu, systemCpu, loadAverage, freePhysical, totalPhysical,
                freeSwap, totalSwap, openFds, maxFds);
    }

    private static double percent(double ratio) {
        return ratio < 0 ? -1 : ratio * 100.0;
    }

    /** 时间窗：展示名、窗口长度、图表降采样步长 */
    public enum Window {
        M5("5m", 5 * 60_000L, 1_000L),
        M15("15m", 15 * 60_000L, 2_000L),
        M30("30m", 30 * 60_000L, 5_000L),
        H1("1h", 60 * 60_000L, 10_000L);

        private final String wireName;
        private final long durationMillis;
        private final long stepMillis;

        Window(String wireName, long durationMillis, long stepMillis) {
            this.wireName = wireName;
            this.durationMillis = durationMillis;
            this.stepMillis = stepMillis;
        }

        public String getWireName() {
            return wireName;
        }

        public long getDurationMillis() {
            return durationMillis;
        }

        public long getStepMillis() {
            return stepMillis;
        }

        public static Window parse(String value) {
            if (value != null) {
                for (Window window : values()) {
                    if (window.wireName.equalsIgnoreCase(value.trim())) {
                        return window;
                    }
                }
            }
            return M15;
        }
    }

    public Summary summary() {
        JvmSample sample = latest;
        if (sample == null) {
            sample = sampleOnce();
        }
        GcSnapshot gc = readGc();
        long peakHeap = Math.max(peakHeapUsed, sample.getHeapUsed());
        int peakThreads = Math.max(peakThreadCount, sample.getThreadCount());
        double peakCpu = Math.max(peakProcessCpu, sample.getProcessCpu());
        return new Summary(sample, System.currentTimeMillis() - startedAtMillis,
                peakHeap, peakThreads, peakCpu, gc.count, gc.timeMillis, gc.collectors,
                sample.getLoadedClasses(), sample.getUnloadedClasses());
    }

    public Series series(String windowName) {
        Window window = Window.parse(windowName);
        WindowSnapshot snapshot = snapshotWindow(window.durationMillis, window.stepMillis, System.currentTimeMillis());
        List<JvmSample> inWindow = snapshot.samples;
        long end = snapshot.endMillis;
        long start = inWindow.isEmpty() ? end : inWindow.get(0).getTimestampMillis();
        return new Series(window.wireName, SAMPLE_INTERVAL_MILLIS, window.stepMillis,
                start, end, Math.max(0L, end - start), downsample(inWindow, window.stepMillis),
                stats(inWindow));
    }

    /**
     * 按固定时间网格（epoch 对齐）分桶：同一历史样本永远落在同一个桶里，
     * 不会因为窗口起点随新样本推进而重新分组，保证历史波形点稳定。
     */
    private static List<Point> downsample(List<JvmSample> samples, long stepMillis) {
        Map<Long, Bucket> buckets = new LinkedHashMap<>();
        for (JvmSample sample : samples) {
            long index = Math.floorDiv(sample.getTimestampMillis(), stepMillis);
            Bucket bucket = buckets.get(index);
            if (bucket == null) {
                bucket = new Bucket();
                buckets.put(index, bucket);
            }
            bucket.add(sample);
        }
        List<Point> points = new ArrayList<>(buckets.size());
        for (Bucket bucket : buckets.values()) {
            points.add(bucket.toPoint());
        }
        return points;
    }

    private static Map<String, Stats> stats(List<JvmSample> samples) {
        Map<String, Stats> result = new LinkedHashMap<>();
        result.put("heapUsed", statsOf(samples, JvmSample::getHeapUsed));
        result.put("cpuProcess", statsOf(samples, JvmSample::getProcessCpu));
        result.put("threads", statsOf(samples, JvmSample::getThreadCount));
        return result;
    }

    private static Stats statsOf(List<JvmSample> samples, java.util.function.ToDoubleFunction<JvmSample> getter) {
        if (samples.isEmpty()) {
            return new Stats(0, 0, 0, 0);
        }
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        double sum = 0;
        for (JvmSample sample : samples) {
            double value = getter.applyAsDouble(sample);
            min = Math.min(min, value);
            max = Math.max(max, value);
            sum += value;
        }
        double last = getter.applyAsDouble(samples.get(samples.size() - 1));
        return new Stats(min, sum / samples.size(), max, last);
    }

    private static final class Bucket {
        private long t;
        private long heapUsed;
        private long heapCommitted;
        private double cpuProcess;
        private double cpuSystem;
        private int threads;
        private long gcCount;
        private long gcTimeMillis;
        private List<JvmGcCollector> gcCollectors;
        private long directBuffers;
        private int count;

        private void add(JvmSample sample) {
            t = sample.getTimestampMillis();
            heapUsed += sample.getHeapUsed();
            heapCommitted += sample.getHeapCommitted();
            cpuProcess += sample.getProcessCpu();
            cpuSystem += sample.getSystemCpu();
            threads += sample.getThreadCount();
            directBuffers += sample.getDirectBufferUsed();
            gcCount = sample.getGcCount();
            gcTimeMillis = sample.getGcTimeMillis();
            if (sample.getGcCollectors() != null) {
                gcCollectors = sample.getGcCollectors();
            }
            count++;
        }

        private Point toPoint() {
            return new Point(t, heapUsed / count, heapCommitted / count,
                    cpuProcess / count, cpuSystem / count, threads / count,
                    gcCount, gcTimeMillis, gcCollectors, directBuffers / count);
        }
    }

    @Getter
    @AllArgsConstructor
    public static final class Series {
        private final String window;
        private final long sampleIntervalMillis;
        private final long stepMillis;
        private final long startMillis;
        private final long endMillis;
        private final long availableMillis;
        private final List<Point> points;
        private final Map<String, Stats> stats;
    }

    @Getter
    @AllArgsConstructor
    public static final class Point {
        private final long t;
        private final long heapUsed;
        private final long heapCommitted;
        private final double cpuProcess;
        private final double cpuSystem;
        private final int threads;
        private final long gcCount;
        private final long gcTimeMillis;
        private final List<JvmGcCollector> gcCollectors;
        private final long directBuffers;
    }

    @Getter
    @AllArgsConstructor
    public static final class Stats {
        private final double min;
        private final double avg;
        private final double max;
        private final double last;
    }

    @Getter
    @AllArgsConstructor
    public static final class Summary {
        private final JvmSample sample;
        private final long uptimeMillis;
        private final long peakHeapUsed;
        private final int peakThreadCount;
        private final double peakProcessCpu;
        private final long gcCount;
        private final long gcTimeMillis;
        private final List<JvmGcCollector> gcCollectors;
        private final long loadedClasses;
        private final long unloadedClasses;
    }

    private static final class GcSnapshot {
        private final long count;
        private final long timeMillis;
        private final List<JvmGcCollector> collectors;

        private GcSnapshot(long count, long timeMillis, List<JvmGcCollector> collectors) {
            this.count = count;
            this.timeMillis = timeMillis;
            this.collectors = collectors;
        }
    }

    private static final class Buffers {
        private final long direct;
        private final long mapped;
        private final long nettyDirect;
        private final long nettyHeap;

        private Buffers(long direct, long mapped, long nettyDirect, long nettyHeap) {
            this.direct = direct;
            this.mapped = mapped;
            this.nettyDirect = nettyDirect;
            this.nettyHeap = nettyHeap;
        }
    }

    private static final class OsSnapshot {
        private final double processCpu;
        private final double systemCpu;
        private final double loadAverage;
        private final long freePhysical;
        private final long totalPhysical;
        private final long freeSwap;
        private final long totalSwap;
        private final long openFds;
        private final long maxFds;

        private OsSnapshot(double processCpu, double systemCpu, double loadAverage, long freePhysical,
                           long totalPhysical, long freeSwap, long totalSwap, long openFds, long maxFds) {
            this.processCpu = processCpu;
            this.systemCpu = systemCpu;
            this.loadAverage = loadAverage;
            this.freePhysical = freePhysical;
            this.totalPhysical = totalPhysical;
            this.freeSwap = freeSwap;
            this.totalSwap = totalSwap;
            this.openFds = openFds;
            this.maxFds = maxFds;
        }
    }
}
