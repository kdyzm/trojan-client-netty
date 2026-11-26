package com.kdyzm.trojan.client.netty.geo;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import static com.kdyzm.trojan.client.netty.geo.ProtoTestUtil.bytes;
import static com.kdyzm.trojan.client.netty.geo.ProtoTestUtil.concat;
import static com.kdyzm.trojan.client.netty.geo.ProtoTestUtil.number;
import static com.kdyzm.trojan.client.netty.geo.ProtoTestUtil.string;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class GeoProtoDecoderTest {

    /**
     * 直接使用 v2ray Domain.Type 的原始数值编码，避免依赖枚举声明顺序。
     * Plain=0, Regex=1, Domain=2, Full=3。
     */
    private byte[] domain(int type, String value) {
        return concat(number(1, type), string(2, value));
    }

    private byte[] geoSite(String code, byte[]... domains) {
        byte[] body = string(1, code);
        for (byte[] domain : domains) {
            body = concat(body, bytes(2, domain));
        }
        return body;
    }

    private byte[] geoSiteList(byte[]... entries) {
        byte[] body = new byte[0];
        for (byte[] entry : entries) {
            body = concat(body, bytes(1, entry));
        }
        return body;
    }

    @Test
    public void testDomainTypeNumericContract() {
        assertEquals(GeoDomainType.PLAIN, GeoDomainType.fromInt(0));
        assertEquals(GeoDomainType.REGEX, GeoDomainType.fromInt(1));
        assertEquals(GeoDomainType.DOMAIN, GeoDomainType.fromInt(2));
        assertEquals(GeoDomainType.FULL, GeoDomainType.fromInt(3));

        byte[] cn = geoSite("cn",
                domain(0, "google"),
                domain(1, "^.*[.]cn$"),
                domain(2, "baidu.com"),
                domain(3, "qq.com"));
        List<GeoDomain> decoded = GeoProtoDecoder.decodeGeoSite(geoSiteList(cn)).get("cn");
        assertEquals(GeoDomainType.PLAIN, decoded.get(0).getType());
        assertEquals(GeoDomainType.REGEX, decoded.get(1).getType());
        assertEquals(GeoDomainType.DOMAIN, decoded.get(2).getType());
        assertEquals(GeoDomainType.FULL, decoded.get(3).getType());
    }

    @Test
    public void testDecodeGeoSiteTypes() {
        byte[] cn = geoSite("cn",
                domain(2, "baidu.com"),
                domain(3, "qq.com"),
                domain(0, "google"),
                domain(1, "^.*[.]cn$"));
        Map<String, List<GeoDomain>> result = GeoProtoDecoder.decodeGeoSite(geoSiteList(cn));
        assertEquals(1, result.size());
        assertEquals(4, result.get("cn").size());
        assertEquals(GeoDomainType.REGEX, result.get("cn").get(3).getType());
    }

    @Test
    public void testDecodeSkipsUnknownFields() {
        byte[] cn = geoSite("cn", domain(2, "baidu.com"));
        byte[] withUnknown = concat(cn, number(99, 123));
        Map<String, List<GeoDomain>> result = GeoProtoDecoder.decodeGeoSite(geoSiteList(withUnknown));
        assertEquals(1, result.get("cn").size());
    }

    @Test
    public void testDecodeGzipWrappedData() throws Exception {
        byte[] raw = geoSiteList(geoSite("cn", domain(2, "baidu.com")));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(raw);
        }
        Map<String, List<GeoDomain>> result = GeoProtoDecoder.decodeGeoSite(out.toByteArray());
        assertEquals(1, result.size());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testTruncatedDataRejected() {
        byte[] raw = geoSiteList(geoSite("cn", domain(2, "baidu.com")));
        byte[] truncated = new byte[raw.length - 3];
        System.arraycopy(raw, 0, truncated, 0, truncated.length);
        GeoProtoDecoder.decodeGeoSite(truncated);
    }

    @Test
    public void testDecodeGeoIp() {
        byte[] cidr4 = concat(bytes(1, new byte[]{1, 2, 3, 0}), number(2, 24));
        byte[] cidr6 = concat(bytes(1, new byte[16]), number(2, 128));
        byte[] geoip = concat(string(1, "cn"), bytes(2, cidr4), bytes(2, cidr6), number(3, 0));
        byte[] list = bytes(1, geoip);
        Map<String, GeoIpEntry> result = GeoProtoDecoder.decodeGeoIp(list);
        assertEquals(2, result.get("cn").getCidrs().size());
        assertTrue(!result.get("cn").isReverseMatch());
    }
}
