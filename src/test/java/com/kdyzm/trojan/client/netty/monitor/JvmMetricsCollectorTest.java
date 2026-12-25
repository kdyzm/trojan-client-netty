package com.kdyzm.trojan.client.netty.monitor;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class JvmMetricsCollectorTest {

    private JvmSample sample(long time, long heap, int threads, double cpu) {
        return sample(time, heap, threads, cpu, Collections.singletonList(
                new JvmGcCollector("PS Scavenge", 1, 2)));
    }

    private JvmSample sample(long time, long heap, int threads, double cpu,
                             java.util.List<JvmGcCollector> collectors) {
        return JvmSample.builder()
                .timestampMillis(time)
                .heapUsed(heap).heapCommitted(heap).heapMax(heap * 2)
                .nonHeapUsed(1).nonHeapCommitted(2)
                .processCpu(cpu).systemCpu(cpu)
                .threadCount(threads).daemonThreadCount(1)
                .loadedClasses(10).unloadedClasses(0)
                .gcCount(1).gcTimeMillis(2).gcCollectors(collectors)
                .directBufferUsed(3).mappedBufferUsed(4)
                .nettyDirectUsed(5).nettyHeapUsed(6)
                .loadAverage(0.1)
                .freePhysical(7).totalPhysical(8).freeSwap(9).totalSwap(10)
                .openFds(11).maxFds(12)
                .pools(Collections.singletonList(new JvmMemoryPool("Eden Space", 1, 2, 3)))
                .build();
    }

    @Test
    public void testSampleOnceReadsJmx() {
        JvmMetricsCollector collector = new JvmMetricsCollector();
        JvmSample sample = collector.sampleOnce();
        assertNotNull(sample);
        assertTrue(sample.getTimestampMillis() > 0);
        assertTrue(sample.getThreadCount() > 0);
        assertNotNull(sample.getPools());
        assertNotNull(sample.getGcCollectors());
        assertTrue(sample.getHeapMax() >= -1);
    }

    @Test
    public void testRingBufferKeepsLatest3600Samples() {
        JvmMetricsCollector collector = new JvmMetricsCollector();
        for (int i = 0; i < 3605; i++) {
            collector.addSample(sample(i * 1000L, 100, 10, 1));
        }
        assertEquals(3600, collector.sampleCount());
        assertEquals(3604000L, collector.latest().getTimestampMillis());
    }

    @Test
    public void testPeaksTrackMaximumSinceStart() {
        JvmMetricsCollector collector = new JvmMetricsCollector();
        collector.addSample(sample(1000, 100, 10, 5));
        collector.addSample(sample(2000, 300, 50, 40));
        collector.addSample(sample(3000, 200, 20, 10));
        assertEquals(300L, collector.peakHeapUsed());
        assertEquals(50, collector.peakThreadCount());
        assertEquals(40.0, collector.peakProcessCpu(), 0.001);
    }

    @Test
    public void testStartStopIsIdempotent() {
        JvmMetricsCollector collector = new JvmMetricsCollector();
        //重复启动/停止不抛异常即通过
        collector.start();
        collector.start();
        collector.stop();
        collector.stop();
    }

    @Test
    public void testWindowParseAndFallback() {
        assertEquals(JvmMetricsCollector.Window.M5, JvmMetricsCollector.Window.parse("5m"));
        assertEquals(JvmMetricsCollector.Window.M15, JvmMetricsCollector.Window.parse("15m"));
        assertEquals(JvmMetricsCollector.Window.M30, JvmMetricsCollector.Window.parse("30m"));
        assertEquals(JvmMetricsCollector.Window.H1, JvmMetricsCollector.Window.parse("1h"));
        assertEquals(JvmMetricsCollector.Window.M15, JvmMetricsCollector.Window.parse("bad"));
        assertEquals(JvmMetricsCollector.Window.M15, JvmMetricsCollector.Window.parse(null));
    }

    @Test
    public void testSeriesFiltersWindowAndDownsamples() {
        JvmMetricsCollector collector = new JvmMetricsCollector();
        long end = 1_800_000_000_000L;
        //16 分钟、1 秒一个点，共 961 个；最后一点作为当前时间
        for (int i = 0; i <= 960; i++) {
            long t = end - (960L - i) * 1000L;
            collector.addSample(sample(t, 100 + i, 10, i % 50));
        }
        JvmMetricsCollector.Series series = collector.series("15m");
        assertEquals("15m", series.getWindow());
        assertEquals(2_000L, series.getStepMillis());
        assertTrue(series.getPoints().size() >= 449 && series.getPoints().size() <= 452);
        assertTrue(series.getAvailableMillis() >= 880_000L && series.getAvailableMillis() <= 905_000L);
        assertTrue(series.getStats().get("heapUsed").getMax() > series.getStats().get("heapUsed").getMin());
    }

    @Test
    public void testSamplingIntervalIsOneSecond() {
        assertEquals(1000L, JvmMetricsCollector.SAMPLE_INTERVAL_MILLIS);
    }

    @Test
    public void testSeriesIgnoresSamplesOutsideWindow() {
        JvmMetricsCollector collector = new JvmMetricsCollector();
        long end = 1_800_000_000_000L;
        for (int i = 0; i <= 960; i++) {
            long t = end - (960L - i) * 1000L;
            collector.addSample(sample(t, 100 + i, 10, 1));
        }
        JvmMetricsCollector.Series series = collector.series("5m");
        assertEquals(1_000L, series.getStepMillis());
        assertTrue(series.getPoints().size() >= 299 && series.getPoints().size() <= 302);
        //5 分钟窗口只包含最后 301 个样本，heap 最小值不应回到 16 分钟前的 100
        assertTrue(series.getStats().get("heapUsed").getMin() >= 700);
    }

    @Test
    public void testDownsampleBucketsAlignedToFixedTimeGrid() {
        JvmMetricsCollector collector = new JvmMetricsCollector();
        long base = 1_800_000_000_000L;
        //窗口首个样本未对齐步长边界；按固定 epoch 网格，后两个样本应跨入各自桶
        collector.addSample(sample(base + 2100, 100, 10, 1));
        collector.addSample(sample(base + 2600, 200, 10, 1));
        collector.addSample(sample(base + 4000, 300, 10, 1));
        JvmMetricsCollector.Series series = collector.series("15m");
        assertEquals(2, series.getPoints().size());
        assertEquals(base + 2600, series.getPoints().get(0).getT());
        assertEquals(150L, series.getPoints().get(0).getHeapUsed());
        assertEquals(base + 4000, series.getPoints().get(1).getT());
        assertEquals(300L, series.getPoints().get(1).getHeapUsed());
    }

    @Test
    public void testExistingPointsStayStableWhenNewSampleArrives() {
        JvmMetricsCollector collector = new JvmMetricsCollector();
        long base = 1_800_000_000_000L;
        for (int i = 0; i <= 900; i++) {
            collector.addSample(sample(base - 900_000L + i * 1000L, 1000 + i, 10, 1));
        }
        JvmMetricsCollector.Series first = collector.series("15m");
        collector.addSample(sample(base + 2100, 9999, 10, 1));
        JvmMetricsCollector.Series second = collector.series("15m");
        int compared = 0;
        for (JvmMetricsCollector.Point current : second.getPoints()) {
            for (JvmMetricsCollector.Point old : first.getPoints()) {
                if (old.getT() == current.getT()) {
                    assertEquals(old.getHeapUsed(), current.getHeapUsed());
                    compared++;
                    break;
                }
            }
        }
        assertTrue(compared > 400);
    }

    @Test
    public void testWindowCutoffAlignedToBucketBoundary() {
        JvmMetricsCollector collector = new JvmMetricsCollector();
        long base = 1_800_000_000_000L;
        //同一 2 秒桶内的两个样本都应保留：窗口起点对齐到桶边界而不是被截断
        collector.addSample(sample(base - 898_000L, 300, 10, 1));
        collector.addSample(sample(base - 897_000L, 400, 10, 1));
        collector.addSample(sample(base + 2100L, 500, 10, 1));
        JvmMetricsCollector.Series series = collector.series("15m");
        JvmMetricsCollector.Point first = series.getPoints().get(0);
        assertEquals(base - 897_000L, first.getT());
        assertEquals(350L, first.getHeapUsed());
    }

    @Test
    public void testSeriesPointsCarryGcCollectors() {
        JvmMetricsCollector collector = new JvmMetricsCollector();
        long end = 1_800_000_000_000L;
        for (int i = 0; i <= 300; i++) {
            long t = end - (300L - i) * 1000L;
            collector.addSample(sample(t, 100, 10, 1, Arrays.asList(
                    new JvmGcCollector("PS Scavenge", i, i * 2L),
                    new JvmGcCollector("PS MarkSweep", 0, 0))));
        }
        JvmMetricsCollector.Series series = collector.series("5m");
        JvmMetricsCollector.Point last = series.getPoints().get(series.getPoints().size() - 1);
        assertEquals(2, last.getGcCollectors().size());
        assertEquals("PS Scavenge", last.getGcCollectors().get(0).getName());
        assertEquals(300L, last.getGcCollectors().get(0).getCount());
    }

    @Test
    public void testEmptySeriesHasNoPoints() {
        JvmMetricsCollector collector = new JvmMetricsCollector();
        JvmMetricsCollector.Series series = collector.series("5m");
        assertTrue(series.getPoints().isEmpty());
        assertEquals(0L, series.getAvailableMillis());
    }

    @Test
    public void testSummaryIncludesUptimeAndPeaks() {
        JvmMetricsCollector collector = new JvmMetricsCollector();
        collector.addSample(sample(System.currentTimeMillis(), 300, 50, 40));
        JvmMetricsCollector.Summary summary = collector.summary();
        assertNotNull(summary.getSample());
        assertTrue(summary.getUptimeMillis() >= 0);
        assertEquals(300L, summary.getPeakHeapUsed());
        assertEquals(50, summary.getPeakThreadCount());
        assertEquals(40.0, summary.getPeakProcessCpu(), 0.001);
        assertNotNull(summary.getGcCollectors());
    }
}
