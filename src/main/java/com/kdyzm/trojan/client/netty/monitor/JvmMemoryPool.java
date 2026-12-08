package com.kdyzm.trojan.client.netty.monitor;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** 单个 JVM 内存池的一次采样。不可用字段为 -1。 */
@Getter
@AllArgsConstructor
public final class JvmMemoryPool {
    private final String name;
    private final long used;
    private final long committed;
    private final long max;
}
