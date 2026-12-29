package com.kdyzm.trojan.client.netty.proxy;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Hysteria2 分享链接解析与 sing-box 出站映射。
 */
public final class Hysteria2Codec implements ProtocolCodec {

    private static final Set<String> ALLOWED_PARAMS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "sni", "insecure", "obfs", "obfs-password", "mport", "pinSHA256", "up", "down", "alpn")));

    @Override
    public ProtocolType protocol() {
        return ProtocolType.HYSTERIA2;
    }

    @Override
    public ProxyNode parseLink(String link, String id) {
        LinkSupport.ParsedLink parsed = LinkSupport.splitLink(link);
        LinkSupport.requireScheme(parsed.scheme, "hysteria2", "hy2");
        Map<String, String> params = parsed.query;
        LinkSupport.rejectUnknownParams(params, ALLOWED_PARAMS);

        String password = LinkSupport.requireCredential(parsed.credential, "Hysteria2", "密码");
        String pinSha256 = LinkSupport.trimToNull(params.get("pinSHA256"));
        if (pinSha256 != null) {
            // 提前校验 pin 格式，避免静默丢弃证书固定参数
            decodePinSha256(pinSha256);
        }

        return ProxyNode.builder()
                .id(id)
                .name(parsed.name)
                .protocol(ProtocolType.HYSTERIA2)
                .server(parsed.host)
                .port(parsed.port)
                .source(NodeSource.MANUAL)
                .password(password)
                .sni(LinkSupport.trimToNull(params.get("sni")))
                .allowInsecure(LinkSupport.parseBoolean("insecure", params.get("insecure")))
                .obfsType(LinkSupport.trimToNull(params.get("obfs")))
                .obfsPassword(LinkSupport.blankToNull(params.get("obfs-password")))
                .portHopping(LinkSupport.trimToNull(params.get("mport")))
                .pinSha256(pinSha256)
                .alpn(LinkSupport.parseAlpn(params.get("alpn")))
                .upMbps(LinkSupport.parseNonNegativeInt("up", params.get("up")))
                .downMbps(LinkSupport.parseNonNegativeInt("down", params.get("down")))
                .build();
    }

    @Override
    public Map<String, Object> toSingBoxOutbound(ProxyNode node) {
        if (node == null) {
            throw new IllegalArgumentException("节点不能为空");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "hysteria2");
        out.put("tag", "proxy");
        out.put("server", node.getServer());
        out.put("server_port", node.getPort());
        out.put("password", node.getPassword());
        if (node.getUpMbps() != null) {
            out.put("up_mbps", node.getUpMbps());
        }
        if (node.getDownMbps() != null) {
            out.put("down_mbps", node.getDownMbps());
        }
        if (!LinkSupport.isBlank(node.getObfsType())) {
            Map<String, Object> obfs = new LinkedHashMap<>();
            obfs.put("type", node.getObfsType());
            obfs.put("password", node.getObfsPassword() == null ? "" : node.getObfsPassword());
            out.put("obfs", obfs);
        }

        Map<String, Object> tls = new LinkedHashMap<>();
        tls.put("enabled", true);
        if (!LinkSupport.isBlank(node.getSni())) {
            tls.put("server_name", node.getSni());
        }
        boolean hasPin = !LinkSupport.isBlank(node.getPinSha256());
        if (hasPin) {
            // 订阅中的 pinSHA256 是证书 SHA-256（hex，Xray/官方 Hysteria 语义），
            // 与 sing-box 的 certificate_public_key_sha256（公钥 SPKI 的 SHA-256）不兼容；
            // 与 v2rayN 一致：存在 pin 时降级为 insecure，避免连接必然握手失败。
            decodePinSha256(node.getPinSha256());
        }
        tls.put("insecure", node.isAllowInsecure() || hasPin);
        List<String> alpn = LinkSupport.alpnToList(node.getAlpn());
        if (!alpn.isEmpty()) {
            tls.put("alpn", alpn);
        }
        out.put("tls", tls);

        if (!LinkSupport.isBlank(node.getPortHopping())) {
            out.put("server_ports", Collections.singletonList(node.getPortHopping().trim().replace("-", ":")));
        }
        return out;
    }

    /**
     * 校验并把 64 位十六进制 SHA-256 pin 解码为 32 字节。
     */
    private static byte[] decodePinSha256(String pinSha256) {
        String normalized = pinSha256.trim();
        if (normalized.length() != 64) {
            throw new IllegalArgumentException("pinSHA256 必须为 64 位十六进制字符串: " + pinSha256);
        }
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            int high = Character.digit(normalized.charAt(i * 2), 16);
            int low = Character.digit(normalized.charAt(i * 2 + 1), 16);
            if (high < 0 || low < 0) {
                throw new IllegalArgumentException("pinSHA256 必须为 64 位十六进制字符串: " + pinSha256);
            }
            bytes[i] = (byte) ((high << 4) | low);
        }
        return bytes;
    }
}
