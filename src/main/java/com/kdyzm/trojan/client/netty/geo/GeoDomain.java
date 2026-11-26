package com.kdyzm.trojan.client.netty.geo;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class GeoDomain {
    private final GeoDomainType type;
    private final String value;
}
