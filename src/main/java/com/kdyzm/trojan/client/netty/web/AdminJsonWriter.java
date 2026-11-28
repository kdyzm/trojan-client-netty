package com.kdyzm.trojan.client.netty.web;

import com.kdyzm.trojan.client.netty.geo.GeoData;
import com.kdyzm.trojan.client.netty.geo.GeoDownloadSettings;
import com.kdyzm.trojan.client.netty.geo.GeoFileStatus;
import com.kdyzm.trojan.client.netty.geo.GeoStatus;
import com.kdyzm.trojan.client.netty.geo.GeoUpdateRecord;
import com.kdyzm.trojan.client.netty.geo.GeoUpdateSchedule;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.routing.RoutingTable;
import com.kdyzm.trojan.client.netty.rules.RulesState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class AdminJsonWriter {

    private AdminJsonWriter() {
    }

    public static String settings(RoutingTable table) {
        RoutingSettings settings = table.getSettings();
        String effectiveFinal;
        if (settings.getMode().name().equals("GLOBAL")) {
            effectiveFinal = "proxy";
        } else if (settings.getMode().name().equals("DIRECT")) {
            effectiveFinal = "direct";
        } else {
            effectiveFinal = settings.getFinalDecision().name().toLowerCase(Locale.ROOT);
        }
        return MiniJsonWriter.object(
                MiniJsonWriter.field("mode", settings.getMode().wireName()),
                MiniJsonWriter.field("final", settings.getFinalDecision().name().toLowerCase(Locale.ROOT)),
                MiniJsonWriter.field("domainStrategy", settings.getDomainStrategy().wireName()),
                MiniJsonWriter.field("effectiveFinal", effectiveFinal));
    }

    public static String status(RulesState state, GeoStatus geo) {
        String rulesJson = MiniJsonWriter.object(
                MiniJsonWriter.field("version", state.getVersion()),
                MiniJsonWriter.field("loadedAt", state.getLoadedAtMillis()),
                MiniJsonWriter.fieldRaw("error", MiniJsonWriter.nullable(state.getError())));
        String geoJson = MiniJsonWriter.object(
                MiniJsonWriter.field("updateRunning", geo.isUpdateRunning()),
                MiniJsonWriter.fieldRaw("lastError", MiniJsonWriter.nullable(geo.getLastError())),
                MiniJsonWriter.field("lastSuccessMillis", geo.getLastSuccessMillis()),
                MiniJsonWriter.fieldRaw("geoip", file(geo.getGeoip())),
                MiniJsonWriter.fieldRaw("geosite", file(geo.getGeosite())),
                MiniJsonWriter.fieldRaw("missingGeoipCodes", array(geo.getMissingGeoipCodes())),
                MiniJsonWriter.fieldRaw("missingGeositeCodes", array(geo.getMissingGeositeCodes())));
        return MiniJsonWriter.object(
                MiniJsonWriter.fieldRaw("rules", rulesJson),
                MiniJsonWriter.fieldRaw("geo", geoJson));
    }

    public static String geoCodes(GeoData geoData) {
        return MiniJsonWriter.object(
                MiniJsonWriter.fieldRaw("geoip", codeObjects(geoData.ipCodes(), geoData, true)),
                MiniJsonWriter.fieldRaw("geosite", codeObjects(geoData.siteCodes(), geoData, false)));
    }

    public static String geoDownloadSettings(GeoDownloadSettings settings, String localProxyUrl) {
        return MiniJsonWriter.object(
                MiniJsonWriter.field("mode", settings.getMode().wireName()),
                MiniJsonWriter.field("proxyUrl", settings.getProxyUrl()),
                MiniJsonWriter.field("proxyUsername", settings.getProxyUsername()),
                MiniJsonWriter.field("passwordSet", settings.isPasswordSet()),
                MiniJsonWriter.fieldRaw("localProxyUrl", MiniJsonWriter.nullable(localProxyUrl)));
    }

    public static String geoSchedule(GeoUpdateSchedule schedule, long lastSuccessMillis,
                                     long nextRunMillis, List<Long> nextRuns, String timezone) {
        return MiniJsonWriter.object(
                MiniJsonWriter.field("enabled", schedule.isEnabled()),
                MiniJsonWriter.field("cron", schedule.getCron()),
                MiniJsonWriter.field("lastSuccessMillis", lastSuccessMillis),
                MiniJsonWriter.field("nextRunMillis", nextRunMillis),
                MiniJsonWriter.fieldRaw("nextRuns", times(nextRuns)),
                MiniJsonWriter.field("timezone", timezone));
    }

    public static String times(List<Long> values) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(values.get(i));
        }
        return sb.append(']').toString();
    }

    public static String geoHistory(List<GeoUpdateRecord> records) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < records.size(); i++) {
            GeoUpdateRecord record = records.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append(MiniJsonWriter.object(
                    MiniJsonWriter.field("timeMillis", record.getTimeMillis()),
                    MiniJsonWriter.field("trigger", record.getTrigger()),
                    MiniJsonWriter.field("success", record.isSuccess()),
                    MiniJsonWriter.field("durationMillis", record.getDurationMillis()),
                    MiniJsonWriter.field("geoipBytes", record.getGeoipBytes()),
                    MiniJsonWriter.field("geositeBytes", record.getGeositeBytes()),
                    MiniJsonWriter.field("mode", record.getMode()),
                    MiniJsonWriter.fieldRaw("error", MiniJsonWriter.nullable(record.getError()))));
        }
        return sb.append(']').toString();
    }

    private static String codeObjects(Set<String> codes, GeoData geoData, boolean ip) {
        List<String> sorted = new ArrayList<>(codes);
        Collections.sort(sorted);
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < sorted.size(); i++) {
            String code = sorted.get(i);
            if (i > 0) {
                sb.append(',');
            }
            int count = ip ? geoData.ipCidrCount(code) : geoData.siteDomainCount(code);
            sb.append(MiniJsonWriter.object(
                    MiniJsonWriter.field("code", code),
                    MiniJsonWriter.field("count", count)));
        }
        return sb.append(']').toString();
    }

    private static String file(GeoFileStatus status) {
        return MiniJsonWriter.object(
                MiniJsonWriter.field("path", status.getPath()),
                MiniJsonWriter.field("url", status.getUrl()),
                MiniJsonWriter.field("exists", status.isExists()),
                MiniJsonWriter.field("size", status.getSize()),
                MiniJsonWriter.field("downloadedAt", status.getDownloadedAtMillis()),
                MiniJsonWriter.fieldRaw("sha256", MiniJsonWriter.nullable(status.getSha256())));
    }

    private static String array(Iterable<String> values) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (String value : values) {
            if (!first) {
                sb.append(',');
            }
            sb.append(MiniJsonWriter.quote(value));
            first = false;
        }
        return sb.append(']').toString();
    }
}
