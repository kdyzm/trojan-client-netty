package com.kdyzm.trojan.client.netty.geo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class ProtoTestUtil {

    private ProtoTestUtil() {
    }

    public static byte[] varint(long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            out.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        out.write((int) v);
        return out.toByteArray();
    }

    public static byte[] tag(int field, int wire) {
        return varint(((long) field << 3) | wire);
    }

    public static byte[] concat(byte[]... parts) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (byte[] part : parts) {
                out.write(part);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] number(int field, long value) {
        return concat(tag(field, 0), varint(value));
    }

    public static byte[] bytes(int field, byte[] value) {
        return concat(tag(field, 2), varint(value.length), value);
    }

    public static byte[] string(int field, String value) {
        return bytes(field, value.getBytes(StandardCharsets.UTF_8));
    }
}
