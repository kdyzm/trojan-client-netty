package com.kdyzm.trojan.client.netty.web;

import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Slf4j
public final class StaticResources {

    private static final ConcurrentMap<String, byte[]> CACHE = new ConcurrentHashMap<>();

    private StaticResources() {
    }

    public static byte[] load(String path, byte[] fallback) {
        byte[] cached = CACHE.get(path);
        if (cached != null) {
            return cached;
        }
        try (InputStream in = StaticResources.class.getResourceAsStream(path)) {
            if (in == null) {
                log.error("classpath 资源不存在: {}", path);
                return fallback;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            byte[] bytes = out.toByteArray();
            CACHE.putIfAbsent(path, bytes);
            return bytes;
        } catch (IOException e) {
            log.error("读取 classpath 资源失败: {}", path, e);
            return fallback;
        }
    }
}
