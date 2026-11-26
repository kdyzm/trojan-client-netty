package com.kdyzm.trojan.client.netty.geo;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Set;

@Getter
@AllArgsConstructor
public class GeoStatus {
    private final boolean updateRunning;
    private final String lastError;
    private final long lastSuccessMillis;
    private final GeoFileStatus geoip;
    private final GeoFileStatus geosite;
    private final Set<String> missingGeoipCodes;
    private final Set<String> missingGeositeCodes;
}