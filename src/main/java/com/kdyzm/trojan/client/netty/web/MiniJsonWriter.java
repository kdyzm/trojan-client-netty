package com.kdyzm.trojan.client.netty.web;

import com.kdyzm.trojan.client.netty.monitor.MonitorJsonWriter;

public final class MiniJsonWriter {

    private static final String QUOTE = String.valueOf((char) 34);

    private MiniJsonWriter() {
    }

    public static String quote(String value) {
        return QUOTE + MonitorJsonWriter.escape(value == null ? "" : value) + QUOTE;
    }

    public static String nullable(String value) {
        return value == null ? "null" : quote(value);
    }

    public static String field(String name, String value) {
        return quote(name) + ":" + quote(value);
    }

    public static String field(String name, long value) {
        return quote(name) + ":" + value;
    }

    public static String field(String name, boolean value) {
        return quote(name) + ":" + value;
    }

    public static String fieldRaw(String name, String rawJson) {
        return quote(name) + ":" + rawJson;
    }

    public static String object(String... fields) {
        return "{" + String.join(",", fields) + "}";
    }
}
