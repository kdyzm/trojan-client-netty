package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.routing.matcher.CidrBlock;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

public final class GeoProtoDecoder {

    private static final int MAX_MESSAGE_BYTES = 128 * 1024 * 1024;

    private GeoProtoDecoder() {
    }

    public static Map<String, List<GeoDomain>> decodeGeoSite(byte[] data) {
        ProtoReader reader = new ProtoReader(gunzipIfNeeded(data));
        Map<String, List<GeoDomain>> result = new LinkedHashMap<>();
        while (reader.hasMore()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) {
                GeoSiteMessage message = parseGeoSite(reader.readBytes());
                List<GeoDomain> domains = result.get(message.code);
                if (domains == null) {
                    domains = new ArrayList<>();
                    result.put(message.code, domains);
                }
                domains.addAll(message.domains);
            } else {
                reader.skip(wire);
            }
        }
        return result;
    }

    public static Map<String, GeoIpEntry> decodeGeoIp(byte[] data) {
        ProtoReader reader = new ProtoReader(gunzipIfNeeded(data));
        Map<String, GeoIpEntry> result = new LinkedHashMap<>();
        while (reader.hasMore()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) {
                GeoIpMessage message = parseGeoIp(reader.readBytes());
                result.put(message.code, new GeoIpEntry(message.cidrs, message.reverseMatch));
            } else {
                reader.skip(wire);
            }
        }
        return result;
    }

    private static GeoSiteMessage parseGeoSite(byte[] data) {
        ProtoReader reader = new ProtoReader(data);
        String code = null;
        List<GeoDomain> domains = new ArrayList<>();
        while (reader.hasMore()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) {
                code = reader.readString();
            } else if (field == 2 && wire == 2) {
                domains.add(parseDomain(reader.readBytes()));
            } else {
                reader.skip(wire);
            }
        }
        if (code == null) {
            throw new IllegalArgumentException("GeoSite 缺少 code");
        }
        return new GeoSiteMessage(code.toLowerCase(), domains);
    }

    private static GeoDomain parseDomain(byte[] data) {
        ProtoReader reader = new ProtoReader(data);
        int type = 0;
        String value = null;
        while (reader.hasMore()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 0) {
                type = (int) reader.readVarint();
            } else if (field == 2 && wire == 2) {
                value = reader.readString();
            } else {
                reader.skip(wire);
            }
        }
        if (value == null) {
            throw new IllegalArgumentException("Geo Domain 缺少 value");
        }
        return new GeoDomain(GeoDomainType.fromInt(type), value);
    }

    private static GeoIpMessage parseGeoIp(byte[] data) {
        ProtoReader reader = new ProtoReader(data);
        String code = null;
        List<CidrBlock> cidrs = new ArrayList<>();
        boolean reverse = false;
        while (reader.hasMore()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) {
                code = reader.readString();
            } else if (field == 2 && wire == 2) {
                cidrs.add(parseCidr(reader.readBytes()));
            } else if (field == 3 && wire == 0) {
                reverse = reader.readVarint() != 0;
            } else {
                reader.skip(wire);
            }
        }
        if (code == null) {
            throw new IllegalArgumentException("GeoIP 缺少 code");
        }
        return new GeoIpMessage(code.toLowerCase(), cidrs, reverse);
    }

    private static CidrBlock parseCidr(byte[] data) {
        ProtoReader reader = new ProtoReader(data);
        byte[] ip = null;
        int prefix = -1;
        while (reader.hasMore()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) {
                ip = reader.readBytes();
            } else if (field == 2 && wire == 0) {
                prefix = (int) reader.readVarint();
            } else {
                reader.skip(wire);
            }
        }
        if (ip == null || prefix < 0) {
            throw new IllegalArgumentException("CIDR 数据不完整");
        }
        return CidrBlock.fromBytes(ip, prefix);
    }

    private static byte[] gunzipIfNeeded(byte[] data) {
        if (data == null || data.length < 2) {
            throw new IllegalArgumentException("Geo 数据为空");
        }
        if ((data[0] & 0xFF) == 0x1F && (data[1] & 0xFF) == 0x8B) {
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(data))) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    if (out.size() > MAX_MESSAGE_BYTES) {
                        throw new IllegalArgumentException("Geo 数据超过大小上限");
                    }
                }
                return out.toByteArray();
            } catch (IOException e) {
                throw new IllegalArgumentException("Geo gzip 解压失败", e);
            }
        }
        return data;
    }

    private static final class GeoSiteMessage {
        private final String code;
        private final List<GeoDomain> domains;

        private GeoSiteMessage(String code, List<GeoDomain> domains) {
            this.code = code;
            this.domains = domains;
        }
    }

    private static final class GeoIpMessage {
        private final String code;
        private final List<CidrBlock> cidrs;
        private final boolean reverseMatch;

        private GeoIpMessage(String code, List<CidrBlock> cidrs, boolean reverseMatch) {
            this.code = code;
            this.cidrs = cidrs;
            this.reverseMatch = reverseMatch;
        }
    }

    private static final class ProtoReader {
        private final byte[] data;
        private int position;

        private ProtoReader(byte[] data) {
            this.data = data;
        }

        private boolean hasMore() {
            return position < data.length;
        }

        private int readTag() {
            long tag = readVarint();
            if (tag > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("protobuf tag 过大");
            }
            return (int) tag;
        }

        private long readVarint() {
            long result = 0;
            int shift = 0;
            while (true) {
                if (position >= data.length) {
                    throw new IllegalArgumentException("protobuf 数据截断");
                }
                int b = data[position++] & 0xFF;
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
                shift += 7;
                if (shift > 63) {
                    throw new IllegalArgumentException("protobuf varint 过长");
                }
            }
        }

        private byte[] readBytes() {
            long length = readVarint();
            if (length < 0 || length > MAX_MESSAGE_BYTES || position + length > data.length) {
                throw new IllegalArgumentException("protobuf 长度非法或数据截断");
            }
            byte[] result = new byte[(int) length];
            System.arraycopy(data, position, result, 0, result.length);
            position += result.length;
            return result;
        }

        private String readString() {
            return new String(readBytes(), StandardCharsets.UTF_8);
        }

        private void skip(int wire) {
            switch (wire) {
                case 0:
                    readVarint();
                    break;
                case 1:
                    skipBytes(8);
                    break;
                case 2:
                    long length = readVarint();
                    if (length < 0 || length > MAX_MESSAGE_BYTES) {
                        throw new IllegalArgumentException("protobuf 长度非法");
                    }
                    skipBytes((int) length);
                    break;
                case 5:
                    skipBytes(4);
                    break;
                default:
                    throw new IllegalArgumentException("不支持的 protobuf wire type: " + wire);
            }
        }

        private void skipBytes(int count) {
            if (position + count > data.length) {
                throw new IllegalArgumentException("protobuf 数据截断");
            }
            position += count;
        }
    }
}
