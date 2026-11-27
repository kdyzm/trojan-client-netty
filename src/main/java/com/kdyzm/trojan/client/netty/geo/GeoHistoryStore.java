package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.properties.DataPaths;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import javax.annotation.PostConstruct;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * Geo 更新历史：data/geo-history.jsonl，每行一条 JSON，只保留最近 100 条；
 * 追加写，超过上限时原子重写。
 */
@Slf4j
@Component
public class GeoHistoryStore {

    static final int MAX_RECORDS = 100;
    private final Path file;
    private final Deque<GeoUpdateRecord> records = new ArrayDeque<>();

    @Autowired
    public GeoHistoryStore(DataPaths dataPaths) {
        this(dataPaths.geoHistoryFile());
    }

    public GeoHistoryStore(Path file) {
        this.file = file;
    }

    @PostConstruct
    public synchronized void initialize() {
        records.clear();
        if (!Files.isRegularFile(file)) {
            return;
        }
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                GeoUpdateRecord record = parse(line);
                if (record != null) {
                    records.addLast(record);
                }
            }
            while (records.size() > MAX_RECORDS) {
                records.removeFirst();
            }
        } catch (IOException e) {
            log.warn("读取 Geo 更新历史失败: {}", e.getMessage());
        }
    }

    public synchronized void append(GeoUpdateRecord record) {
        if (record == null) {
            return;
        }
        records.addLast(record);
        boolean rewrite = records.size() > MAX_RECORDS;
        while (records.size() > MAX_RECORDS) {
            records.removeFirst();
        }
        try {
            if (rewrite) {
                rewriteAtomically();
            } else {
                appendLine(record);
            }
        } catch (IOException e) {
            log.warn("写入 Geo 更新历史失败: {}", e.getMessage());
        }
    }

    /** 最新在前 */
    public synchronized List<GeoUpdateRecord> recent(int limit) {
        int capped = limit <= 0 ? MAX_RECORDS : Math.min(limit, MAX_RECORDS);
        List<GeoUpdateRecord> result = new ArrayList<>(capped);
        java.util.Iterator<GeoUpdateRecord> iterator = records.descendingIterator();
        while (iterator.hasNext() && result.size() < capped) {
            result.add(iterator.next());
        }
        return result;
    }

    private void appendLine(GeoUpdateRecord record) throws IOException {
        Path target = file.toAbsolutePath();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(target, (format(record) + System.lineSeparator()).getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private void rewriteAtomically() throws IOException {
        Path target = file.toAbsolutePath();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = Files.createTempFile(parent, "geo-history", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                for (GeoUpdateRecord record : records) {
                    writer.write(format(record));
                    writer.write(System.lineSeparator());
                }
            }
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    static String format(GeoUpdateRecord record) {
        return "{\"timeMillis\":" + record.getTimeMillis()
                + ",\"trigger\":" + jsonString(record.getTrigger())
                + ",\"success\":" + record.isSuccess()
                + ",\"durationMillis\":" + record.getDurationMillis()
                + ",\"geoipBytes\":" + record.getGeoipBytes()
                + ",\"geositeBytes\":" + record.getGeositeBytes()
                + ",\"mode\":" + jsonString(record.getMode())
                + ",\"error\":" + (record.getError() == null ? "null" : jsonString(record.getError()))
                + "}";
    }

    static GeoUpdateRecord parse(String line) {
        if (line == null || line.trim().isEmpty()) {
            return null;
        }
        try {
            Object parsed = new Yaml().load(line);
            if (!(parsed instanceof Map)) {
                return null;
            }
            Map<?, ?> values = (Map<?, ?>) parsed;
            Object error = values.get("error");
            return new GeoUpdateRecord(
                    number(values.get("timeMillis")),
                    string(values.get("trigger")),
                    Boolean.TRUE.equals(values.get("success")),
                    number(values.get("durationMillis")),
                    number(values.get("geoipBytes")),
                    number(values.get("geositeBytes")),
                    string(values.get("mode")),
                    error == null ? null : String.valueOf(error));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static long number(Object value) {
        return value instanceof Number ? ((Number) value).longValue() : 0L;
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String jsonString(String value) {
        if (value == null || value.isEmpty()) {
            return "\"\"";
        }
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('"').toString();
    }
}
