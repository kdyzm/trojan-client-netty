package com.kdyzm.trojan.client.netty.geo;

import java.io.IOException;

public interface GeoDownloader {

    byte[] download(String url, int maxBytes) throws IOException;
}