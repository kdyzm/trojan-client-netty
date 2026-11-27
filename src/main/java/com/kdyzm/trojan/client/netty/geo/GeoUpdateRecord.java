package com.kdyzm.trojan.client.netty.geo;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 一次 Geo 更新的结果记录，用于 Geo 页签的更新历史。
 */
@Getter
@AllArgsConstructor
public class GeoUpdateRecord {

    public static final String TRIGGER_MANUAL = "manual";
    public static final String TRIGGER_SCHEDULED = "scheduled";
    public static final String TRIGGER_STARTUP = "startup";

    private final long timeMillis;
    private final String trigger;
    private final boolean success;
    private final long durationMillis;
    private final long geoipBytes;
    private final long geositeBytes;
    private final String mode;
    private final String error;
}
