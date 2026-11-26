package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.routing.matcher.CidrBlock;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

@Getter
@AllArgsConstructor
public class GeoIpEntry {
    private final List<CidrBlock> cidrs;
    private final boolean reverseMatch;
}
