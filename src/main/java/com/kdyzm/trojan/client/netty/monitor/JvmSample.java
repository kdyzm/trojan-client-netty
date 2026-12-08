package com.kdyzm.trojan.client.netty.monitor;

import lombok.Builder;
import lombok.Getter;

import java.util.List;

/** JVM 指标的一次采样。CPU 为百分比，不可用字段为 -1。 */
@Getter
@Builder
public final class JvmSample {
    private final long timestampMillis;
    private final long heapUsed;
    private final long heapCommitted;
    private final long heapMax;
    private final long nonHeapUsed;
    private final long nonHeapCommitted;
    private final double processCpu;
    private final double systemCpu;
    private final int threadCount;
    private final int daemonThreadCount;
    private final long loadedClasses;
    private final long unloadedClasses;
    private final long gcCount;
    private final long gcTimeMillis;
    private final List<JvmGcCollector> gcCollectors;
    private final long directBufferUsed;
    private final long mappedBufferUsed;
    private final long nettyDirectUsed;
    private final long nettyHeapUsed;
    private final double loadAverage;
    private final long freePhysical;
    private final long totalPhysical;
    private final long freeSwap;
    private final long totalSwap;
    private final long openFds;
    private final long maxFds;
    private final List<JvmMemoryPool> pools;
}
