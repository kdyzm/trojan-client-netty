package com.kdyzm.trojan.client.netty.geo;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class GeoHistoryStoreTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File historyFile() throws Exception {
        return new File(tempFolder.getRoot(), "geo-history.jsonl");
    }

    private GeoUpdateRecord record(long time, boolean success, String error) {
        return new GeoUpdateRecord(time, GeoUpdateRecord.TRIGGER_MANUAL, success, 20L,
                10L, 30L, "direct", error);
    }

    @Test
    public void testRecentReturnsNewestFirst() throws Exception {
        GeoHistoryStore store = new GeoHistoryStore(historyFile().toPath());
        store.append(record(1L, true, null));
        store.append(record(2L, false, "boom"));

        List<GeoUpdateRecord> recent = store.recent(10);
        assertEquals(2, recent.size());
        assertEquals(2L, recent.get(0).getTimeMillis());
        assertEquals("boom", recent.get(0).getError());
        assertEquals(1L, recent.get(1).getTimeMillis());
    }

    @Test
    public void testReloadEscapesSeparatorsAndNewlines() throws Exception {
        File file = historyFile();
        GeoHistoryStore store = new GeoHistoryStore(file.toPath());
        store.append(record(1L, false, "a|b" + System.lineSeparator() + "c"));

        List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).startsWith("{\"timeMillis\":"));
        assertTrue(lines.get(0).contains("\"success\":false"));

        GeoHistoryStore reloaded = new GeoHistoryStore(file.toPath());
        reloaded.initialize();
        List<GeoUpdateRecord> recent = reloaded.recent(10);
        assertEquals(1, recent.size());
        assertEquals("a|b" + System.lineSeparator() + "c", recent.get(0).getError());
        assertEquals(10L, recent.get(0).getGeoipBytes());
        assertEquals(30L, recent.get(0).getGeositeBytes());
    }

    @Test
    public void testSuccessHasNullError() throws Exception {
        GeoHistoryStore store = new GeoHistoryStore(historyFile().toPath());
        store.append(record(1L, true, null));
        assertNull(store.recent(1).get(0).getError());
    }

    @Test
    public void testCapsAtHundredRecords() throws Exception {
        File file = historyFile();
        GeoHistoryStore store = new GeoHistoryStore(file.toPath());
        for (int i = 0; i < 105; i++) {
            store.append(record(i, true, null));
        }
        List<GeoUpdateRecord> recent = store.recent(1000);
        assertEquals(100, recent.size());
        assertEquals(104L, recent.get(0).getTimeMillis());
        assertEquals(5L, recent.get(99).getTimeMillis());

        List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        assertEquals(100, lines.size());
    }

    @Test
    public void testRelativePathStillRewritesAtCap() throws Exception {
        Path file = Paths.get("geo-history-relative-" + System.nanoTime() + ".jsonl");
        try {
            GeoHistoryStore store = new GeoHistoryStore(file);
            for (int i = 0; i < 101; i++) {
                store.append(record(i, true, null));
            }
            assertEquals(100, Files.readAllLines(file, StandardCharsets.UTF_8).size());
            assertEquals(100, store.recent(1000).size());
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
