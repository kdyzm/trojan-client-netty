package com.kdyzm.trojan.client.netty.geo;

public interface GeoAdmin {

    GeoStatus status();

    boolean updateNow();
}