package com.kdyzm.trojan.client.netty.geo;

import com.sun.net.httpserver.HttpServer;
import org.junit.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;

import static org.junit.Assert.assertEquals;

public class HttpGeoDownloaderTest {

    @Test
    public void testDownloadFollowsHttpServer() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/data", exchange -> {
            byte[] body = new byte[]{1, 2, 3, 4};
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            HttpGeoDownloader downloader = new HttpGeoDownloader(2000, 2000);
            byte[] data = downloader.download("http://127.0.0.1:" + port + "/data", 1024);
            assertEquals(4, data.length);
        } finally {
            server.stop(0);
        }
    }

    @Test(expected = IOException.class)
    public void testOversizeRejected() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/big", exchange -> {
            byte[] body = new byte[2048];
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            HttpGeoDownloader downloader = new HttpGeoDownloader(2000, 2000);
            downloader.download("http://127.0.0.1:" + port + "/big", 1024);
        } finally {
            server.stop(0);
        }
    }
}