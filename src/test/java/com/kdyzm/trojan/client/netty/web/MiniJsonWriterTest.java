package com.kdyzm.trojan.client.netty.web;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class MiniJsonWriterTest {

    @Test
    public void testQuoteEscapes() {
        String quoted = MiniJsonWriter.quote("a\"b" + (char) 92 + "c");
        assertTrue(quoted.startsWith(String.valueOf((char) 34)));
        assertTrue(quoted.contains("a" + (char) 92 + (char) 34 + "b"));
    }

    @Test
    public void testObjectAndFields() {
        String json = MiniJsonWriter.object(
                MiniJsonWriter.field("name", "value"),
                MiniJsonWriter.field("count", 3L),
                MiniJsonWriter.field("ok", true),
                MiniJsonWriter.fieldRaw("nested", "[]")
        );
        assertEquals("{\"name\":\"value\",\"count\":3,\"ok\":true,\"nested\":[]}", json);
    }

    @Test
    public void testNullable() {
        assertEquals("null", MiniJsonWriter.nullable(null));
        assertEquals("\"x\"", MiniJsonWriter.nullable("x"));
    }
}
