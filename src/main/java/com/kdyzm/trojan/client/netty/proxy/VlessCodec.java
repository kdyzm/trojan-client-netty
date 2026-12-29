package com.kdyzm.trojan.client.netty.proxy;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * VLESS 分享链接解析与 sing-box 出站映射。
 */
public final class VlessCodec implements ProtocolCodec {

    private static final Set<String> ALLOWED_PARAMS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "type", "security", "flow", "sni", "fp", "pbk", "sid", "insecure",
            "path", "host", "encryption", "headerType", "quicSecurity", "alpn")));

    @Override
    public ProtocolType protocol() {
        return ProtocolType.VLESS;
    }

    @Override
    public ProxyNode parseLink(String link, String id) {
        LinkSupport.ParsedLink parsed = LinkSupport.splitLink(link);
        LinkSupport.requireScheme(parsed.scheme, "vless");
        Map<String, String> params = parsed.query;
        LinkSupport.rejectUnknownParams(params, ALLOWED_PARAMS);

        // 仅接受无害值的安全忽略参数
        requireNoneOrBlank("encryption", params.get("encryption"));
        requireNoneOrBlank("headerType", params.get("headerType"));
        requireNoneOrBlank("quicSecurity", params.get("quicSecurity"));

        String uuid = LinkSupport.requireCredential(parsed.credential, "VLESS", " uuid");

        String transport = LinkSupport.normalizeLower(params.get("type"));
        if (transport == null) {
            transport = "tcp";
        }
        if (!"tcp".equals(transport) && !"ws".equals(transport)) {
            throw new IllegalArgumentException("不支持的参数值: type=" + params.get("type"));
        }

        String security = LinkSupport.normalizeLower(params.get("security"));
        if (security == null) {
            security = "none";
        }
        if (!"tls".equals(security) && !"reality".equals(security) && !"none".equals(security)) {
            throw new IllegalArgumentException("不支持的参数值: security=" + params.get("security"));
        }

        String flow = LinkSupport.normalizeLower(params.get("flow"));
        if (flow != null && !"xtls-rprx-vision".equals(flow)) {
            throw new IllegalArgumentException("不支持的参数值: flow=" + params.get("flow"));
        }

        String wsPath = null;
        String wsHost = null;
        if ("ws".equals(transport)) {
            wsPath = LinkSupport.trimToNull(params.get("path"));
            if (wsPath == null) {
                wsPath = "/";
            }
            wsHost = LinkSupport.trimToNull(params.get("host"));
        }

        return ProxyNode.builder()
                .id(id)
                .name(parsed.name)
                .protocol(ProtocolType.VLESS)
                .server(parsed.host)
                .port(parsed.port)
                .source(NodeSource.MANUAL)
                .uuid(uuid)
                .flow(flow)
                .transport(transport)
                .security(security)
                .sni(LinkSupport.trimToNull(params.get("sni")))
                .fingerprint(LinkSupport.trimToNull(params.get("fp")))
                .publicKey(LinkSupport.trimToNull(params.get("pbk")))
                .shortId(LinkSupport.trimToNull(params.get("sid")))
                .alpn(LinkSupport.parseAlpn(params.get("alpn")))
                .allowInsecure(LinkSupport.parseBoolean("insecure", params.get("insecure")))
                .wsPath(wsPath)
                .wsHost(wsHost)
                .build();
    }

    private static void requireNoneOrBlank(String key, String value) {
        String normalized = LinkSupport.normalizeLower(value);
        if (normalized != null && !"none".equals(normalized)) {
            throw new IllegalArgumentException("不支持的参数值: " + key + "=" + value);
        }
    }

    @Override
    public Map<String, Object> toSingBoxOutbound(ProxyNode node) {
        if (node == null) {
            throw new IllegalArgumentException("节点不能为空");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "vless");
        out.put("tag", "proxy");
        out.put("server", node.getServer());
        out.put("server_port", node.getPort());
        out.put("uuid", node.getUuid());
        if (!LinkSupport.isBlank(node.getFlow())) {
            out.put("flow", node.getFlow());
        }

        String security = LinkSupport.normalizeLower(node.getSecurity());
        if ("tls".equals(security) || "reality".equals(security)) {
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

            Map<String, Object> utls = new LinkedHashMap<>();
            utls.put("enabled", true);
            String fingerprint = LinkSupport.isBlank(node.getFingerprint()) ? "chrome" : node.getFingerprint();
            utls.put("fingerprint", fingerprint);
            tls.put("utls", utls);

            if ("reality".equals(security)) {
                if (LinkSupport.isBlank(node.getPublicKey())) {
                    throw new IllegalArgumentException("VLESS Reality 节点 publicKey 不能为空");
                }
                Map<String, Object> reality = new LinkedHashMap<>();
                reality.put("enabled", true);
                reality.put("public_key", node.getPublicKey());
                reality.put("short_id", node.getShortId() == null ? "" : node.getShortId());
                tls.put("reality", reality);
            }
            out.put("tls", tls);
        }

        String transport = LinkSupport.normalizeLower(node.getTransport());
        if ("ws".equals(transport)) {
            Map<String, Object> ws = new LinkedHashMap<>();
            ws.put("type", "ws");
            ws.put("path", LinkSupport.isBlank(node.getWsPath()) ? "/" : node.getWsPath());
            if (!LinkSupport.isBlank(node.getWsHost())) {
                Map<String, Object> headers = new LinkedHashMap<>();
                headers.put("Host", node.getWsHost());
                ws.put("headers", headers);
            }
            out.put("transport", ws);
        }
        return out;
    }
}
