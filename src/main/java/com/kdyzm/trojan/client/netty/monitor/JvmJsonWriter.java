package com.kdyzm.trojan.client.netty.monitor;

import java.util.List;
import java.util.Map;

/** JVM 监控 JSON 序列化；沿用 MonitorJsonWriter 的转义规则。 */
public final class JvmJsonWriter {

    private JvmJsonWriter() {
    }

    public static String summary(JvmMetricsCollector.Summary summary, String timezone) {
        JvmSample s = summary.getSample();
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');
        field(sb, "since", s.getTimestampMillis() - summary.getUptimeMillis()).append(',');
        field(sb, "uptimeMillis", summary.getUptimeMillis()).append(',');
        sb.append("\"cpu\":").append(obj(
                field("process", s.getProcessCpu()),
                field("system", s.getSystemCpu()),
                field("peak", summary.getPeakProcessCpu()))).append(',');
        sb.append("\"heap\":").append(obj(
                field("used", s.getHeapUsed()),
                field("committed", s.getHeapCommitted()),
                field("max", s.getHeapMax()),
                field("peakUsed", summary.getPeakHeapUsed()))).append(',');
        sb.append("\"nonHeap\":").append(obj(
                field("used", s.getNonHeapUsed()),
                field("committed", s.getNonHeapCommitted()))).append(',');
        sb.append("\"threads\":").append(obj(
                field("count", s.getThreadCount()),
                field("daemon", s.getDaemonThreadCount()),
                field("peak", summary.getPeakThreadCount()))).append(',');
        sb.append("\"gc\":{\"count\":").append(summary.getGcCount())
                .append(",\"timeMillis\":").append(summary.getGcTimeMillis())
                .append(",\"collectors\":").append(collectors(summary.getGcCollectors())).append('}').append(',');
        sb.append("\"classes\":").append(obj(
                field("loaded", summary.getLoadedClasses()),
                field("unloaded", summary.getUnloadedClasses()),
                field("current", summary.getLoadedClasses() - summary.getUnloadedClasses()))).append(',');
        sb.append("\"os\":").append(obj(
                field("loadAverage", s.getLoadAverage()),
                field("freePhysical", s.getFreePhysical()),
                field("totalPhysical", s.getTotalPhysical()),
                field("freeSwap", s.getFreeSwap()),
                field("totalSwap", s.getTotalSwap()),
                field("openFds", s.getOpenFds()),
                field("maxFds", s.getMaxFds()))).append(',');
        sb.append("\"pools\":").append(pools(s.getPools())).append(',');
        sb.append("\"buffers\":").append(obj(
                field("direct", s.getDirectBufferUsed()),
                field("mapped", s.getMappedBufferUsed()),
                field("nettyDirect", s.getNettyDirectUsed()),
                field("nettyHeap", s.getNettyHeapUsed()))).append(',');
        sb.append("\"timezone\":\"").append(MonitorJsonWriter.escape(timezone == null ? "" : timezone)).append('"');
        sb.append('}');
        return sb.toString();
    }

    public static String series(JvmMetricsCollector.Series series) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append('{');
        sb.append("\"window\":\"").append(MonitorJsonWriter.escape(series.getWindow())).append("\",");
        field(sb, "sampleIntervalMillis", series.getSampleIntervalMillis()).append(',');
        field(sb, "stepMillis", series.getStepMillis()).append(',');
        field(sb, "startMillis", series.getStartMillis()).append(',');
        field(sb, "endMillis", series.getEndMillis()).append(',');
        field(sb, "availableMillis", series.getAvailableMillis()).append(',');
        sb.append("\"points\":[");
        for (int i = 0; i < series.getPoints().size(); i++) {
            JvmMetricsCollector.Point p = series.getPoints().get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append('{');
            field(sb, "t", p.getT()).append(',');
            field(sb, "heapUsed", p.getHeapUsed()).append(',');
            field(sb, "heapCommitted", p.getHeapCommitted()).append(',');
            field(sb, "cpuProcess", p.getCpuProcess()).append(',');
            field(sb, "cpuSystem", p.getCpuSystem()).append(',');
            field(sb, "threads", p.getThreads()).append(',');
            field(sb, "gcCount", p.getGcCount()).append(',');
            field(sb, "gcTimeMillis", p.getGcTimeMillis()).append(',');
            sb.append("\"gcCollectors\":").append(collectors(p.getGcCollectors())).append(',');
            field(sb, "directBuffers", p.getDirectBuffers());
            sb.append('}');
        }
        sb.append("],\"stats\":{");
        int index = 0;
        for (Map.Entry<String, JvmMetricsCollector.Stats> entry : series.getStats().entrySet()) {
            if (index++ > 0) {
                sb.append(',');
            }
            sb.append('"').append(MonitorJsonWriter.escape(entry.getKey())).append("\":{");
            JvmMetricsCollector.Stats stats = entry.getValue();
            field(sb, "min", stats.getMin()).append(',');
            field(sb, "avg", stats.getAvg()).append(',');
            field(sb, "max", stats.getMax()).append(',');
            field(sb, "last", stats.getLast());
            sb.append('}');
        }
        sb.append("}}");
        return sb.toString();
    }

    private static String pools(List<JvmMemoryPool> pools) {
        StringBuilder sb = new StringBuilder(128);
        sb.append('[');
        for (int i = 0; i < pools.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            JvmMemoryPool pool = pools.get(i);
            sb.append('{');
            sb.append("\"name\":\"").append(MonitorJsonWriter.escape(pool.getName())).append("\",");
            field(sb, "used", pool.getUsed()).append(',');
            field(sb, "committed", pool.getCommitted()).append(',');
            field(sb, "max", pool.getMax());
            sb.append('}');
        }
        return sb.append(']').toString();
    }

    private static String collectors(List<JvmGcCollector> collectors) {
        if (collectors == null) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append('[');
        for (int i = 0; i < collectors.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            JvmGcCollector gc = collectors.get(i);
            sb.append('{');
            sb.append("\"name\":\"").append(MonitorJsonWriter.escape(gc.getName())).append("\",");
            field(sb, "count", gc.getCount()).append(',');
            field(sb, "timeMillis", gc.getTimeMillis());
            sb.append('}');
        }
        return sb.append(']').toString();
    }

    private static String obj(String... fields) {
        StringBuilder sb = new StringBuilder(64);
        sb.append('{');
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(fields[i]);
        }
        return sb.append('}').toString();
    }

    private static String field(String name, long value) {
        return "\"" + name + "\":" + value;
    }

    private static String field(String name, double value) {
        return "\"" + name + "\":" + number(value);
    }

    private static StringBuilder field(StringBuilder sb, String name, long value) {
        return sb.append('"').append(name).append("\":").append(value);
    }

    private static StringBuilder field(StringBuilder sb, String name, double value) {
        return sb.append('"').append(name).append("\":").append(number(value));
    }

    private static String number(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return "-1";
        }
        return String.valueOf(Math.round(value * 100.0) / 100.0);
    }
}
