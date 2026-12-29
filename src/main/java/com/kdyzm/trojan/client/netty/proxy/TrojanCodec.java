package com.kdyzm.trojan.client.netty.proxy;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Trojan 分享链接解析与 sing-box 出站映射（原生 Trojan 仍走 Netty 出站，不经此映射）。
 */
public final class TrojanCodec implements ProtocolCodec {

    private static final Set<String> ALLOWED_PARAMS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "sni", "allowInsecure", "type", "alpn")));

    @Override
    public ProtocolType protocol() {
        return ProtocolType.TROJAN;
    }

    @Override
    public ProxyNode parseLink(String link, String id) {
        LinkSupport.ParsedLink parsed = LinkSupport.splitLink(link);
        LinkSupport.requireScheme(parsed.scheme, "trojan");
        Map<String, String> params = parsed.query;
        LinkSupport.rejectUnknownParams(params, ALLOWED_PARAMS);

        String password = LinkSupport.requireCredential(parsed.credential, "Trojan", "密码");
        String type = LinkSupport.normalizeLower(params.get("type"));
        if (type != null && !"tcp".equals(type)) {
            throw new IllegalArgumentException("不支持的参数值: type=" + params.get("type"));
        }

        return ProxyNode.builder()
                .id(id)
                .name(parsed.name)
                .protocol(ProtocolType.TROJAN)
                .server(parsed.host)
                .port(parsed.port)
                .source(NodeSource.MANUAL)
                .password(password)
                .sni(LinkSupport.trimToNull(params.get("sni")))
                .allowInsecure(LinkSupport.parseBoolean("allowInsecure", params.get("allowInsecure")))
                .alpn(LinkSupport.parseAlpn(params.get("alpn")))
                .build();
    }

    @Override
    public Map<String, Object> toSingBoxOutbound(ProxyNode node) {
        if (node == null) {
            throw new IllegalArgumentException("节点不能为空");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "trojan");
        out.put("tag", "proxy");
        out.put("server", node.getServer());
        out.put("server_port", node.getPort());
        out.put("password", node.getPassword());

        Map<String, Object> tls = new LinkedHashMap<>();
        tls.put("enabled", true);
        if (!LinkSupport.isBlank(node.getSni())) {
            tls.put("server_name", node.getSni());
        }
        tls.put("insecure", node.isAllowInsecure());
        List<String> alpn = LinkSupport.alpnToList(node.getAlpn());
        if (!alpn.isEmpty()) {
            tls.put("alpn", alpn);
        }
        out.put("tls", tls);
        return out;
    }
}
