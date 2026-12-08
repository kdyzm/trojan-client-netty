package com.kdyzm.trojan.client.netty.monitor;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** 单个垃圾收集器自 JVM 启动以来的累计值。 */
@Getter
@AllArgsConstructor
public final class JvmGcCollector {
    private final String name;
    private final long count;
    private final long timeMillis;
}
