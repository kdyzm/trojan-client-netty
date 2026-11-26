package com.kdyzm.trojan.client.netty.web;

import com.kdyzm.trojan.client.netty.geo.GeoFileStatus;
import com.kdyzm.trojan.client.netty.geo.GeoStatus;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.routing.RoutingTable;
import com.kdyzm.trojan.client.netty.rules.RulesState;

import java.util.Locale;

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
