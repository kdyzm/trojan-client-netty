package com.kdyzm.trojan.client.netty.monitor;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertTrue;

public class JvmJsonWriterTest {

    private JvmSample sample() {
        return JvmSample.builder()
                .timestampMillis(1000).heapUsed(10).heapCommitted(20).heapMax(30)
                .nonHeapUsed(1).nonHeapCommitted(2)
                .processCpu(3.5).systemCpu(4.5).threadCount(5).daemonThreadCount(1)
                .loadedClasses(6).unloadedClasses(0).gcCount(7).gcTimeMillis(8)
                .gcCollectors(Collections.singletonList(new JvmGcCollector("G1 Young", 7, 8)))
                .directBufferUsed(9).mappedBufferUsed(0).nettyDirectUsed(1).nettyHeapUsed(2)
                .loadAverage(0.5).freePhysical(1).totalPhysical(2).freeSwap(3).totalSwap(4)
                .openFds(5).maxFds(6)
                .pools(Collections.singletonList(new JvmMemoryPool("Eden Space", 1, 2, 3)))
                .build();
    }

    @Test
    public void testSummaryJson() {
        JvmMetricsCollector.Summary summary = new JvmMetricsCollector.Summary(
                sample(), 1234, 30, 5, 9.5, 7, 8,
                Collections.singletonList(new JvmGcCollector("G1 Young", 7, 8)), 6, 0);
        String json = JvmJsonWriter.summary(summary, "Asia/Shanghai");
        assertTrue(json.contains("\"uptimeMillis\":1234"));
        assertTrue(json.contains("\"heap\":{\"used\":10,\"committed\":20,\"max\":30,\"peakUsed\":30}"));
        assertTrue(json.contains("\"gc\":{\"count\":7,\"timeMillis\":8"));
        assertTrue(json.contains("\"name\":\"Eden Space\""));
        assertTrue(json.contains("\"timezone\":\"Asia/Shanghai\""));
    }

    @Test
    public void testSeriesJson() {
        JvmMetricsCollector.Point point = new JvmMetricsCollector.Point(
                1000, 10, 20, 3.5, 4.5, 5, 7, 8,
                Collections.singletonList(new JvmGcCollector("G1 Young", 7, 8)), 9);
        Map<String, JvmMetricsCollector.Stats> stats = new LinkedHashMap<>();
        stats.put("heapUsed", new JvmMetricsCollector.Stats(1, 2, 3, 2));
        JvmMetricsCollector.Series series = new JvmMetricsCollector.Series(
                "15m", 5000, 10000, 0, 1000, 1000,
                Arrays.asList(point), stats);
        String json = JvmJsonWriter.series(series);
        assertTrue(json.contains("\"window\":\"15m\""));
        assertTrue(json.contains("\"stepMillis\":10000"));
        assertTrue(json.contains("\"points\":[{"));
        assertTrue(json.contains("\"gcCollectors\":[{\"name\":\"G1 Young\",\"count\":7,\"timeMillis\":8}]"));
        assertTrue(json.contains("\"stats\":{\"heapUsed\":{\"min\":1.0"));
    }

    @Test
    public void testEmptySeriesJson() {
        JvmMetricsCollector.Series series = new JvmMetricsCollector.Series(
                "5m", 5000, 5000, 0, 0, 0,
                Collections.emptyList(), Collections.emptyMap());
        String json = JvmJsonWriter.series(series);
        assertTrue(json.contains("\"points\":[]"));
        assertTrue(json.contains("\"stats\":{}"));
    }
}
