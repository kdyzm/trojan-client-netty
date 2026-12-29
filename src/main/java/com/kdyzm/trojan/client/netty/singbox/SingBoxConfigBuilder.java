package com.kdyzm.trojan.client.netty.singbox;

import com.kdyzm.trojan.client.netty.proxy.NodeSource;
import com.kdyzm.trojan.client.netty.proxy.ProtocolCodec;
import com.kdyzm.trojan.client.netty.proxy.ProtocolType;
import com.kdyzm.trojan.client.netty.proxy.ProxyCodecRegistry;
import com.kdyzm.trojan.client.netty.proxy.ProxyNode;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * sing-box 单节点配置生成器：生成本地 SOCKS5 入站 + 单个代理出站的 JSON 配置。
 * 不依赖外部 JSON 库，递归序列化 Map/List/String/Number/Boolean 并正确转义字符串。
 */
public class SingBoxConfigBuilder {

    private static final String LOCAL_INBOUND_TAG = "local-socks";
    private static final String LOCAL_LISTEN = "127.0.0.1";

    private final ProxyCodecRegistry registry = new ProxyCodecRegistry();

    /**
     * 按节点与本地端口生成 sing-box 配置 JSON。
     * 原生 Trojan 节点（source=NATIVE）、未知协议或非法端口抛出 IllegalArgumentException。
     */
    public String build(ProxyNode node, int localPort) {
        if (node == null) {
            throw new IllegalArgumentException("节点不能为空");
        }
        if (localPort <= 0 || localPort > 65535) {
            throw new IllegalArgumentException("本地端口非法: " + localPort);
        }
        if (node.getSource() == NodeSource.NATIVE) {
            throw new IllegalArgumentException("原生 Trojan 节点不通过 sing-box 出站");
        }
        ProtocolType protocol = node.getProtocol();
        if (protocol == null) {
            throw new IllegalArgumentException("节点协议不能为空");
        }
        ProtocolCodec codec = registry.codec(protocol);
        Map<String, Object> outbound = codec.toSingBoxOutbound(node);

        Map<String, Object> log = new LinkedHashMap<>();
        log.put("level", "warn");

        Map<String, Object> inbound = new LinkedHashMap<>();
        inbound.put("type", "socks");
        inbound.put("tag", LOCAL_INBOUND_TAG);
        inbound.put("listen", LOCAL_LISTEN);
        inbound.put("listen_port", localPort);

        Map<String, Object> config = new LinkedHashMap<>();
        config.put("log", log);
        config.put("inbounds", Collections.singletonList(inbound));
        config.put("outbounds", Collections.singletonList(outbound));
        return toJson(config);
    }

    /**
     * 递归序列化为 JSON 文本；支持 null/String/Number/Boolean/Map/List。
     */
    static String toJson(Object value) {
        StringBuilder builder = new StringBuilder();
        appendJson(builder, value);
        return builder.toString();
    }

    private static void appendJson(StringBuilder builder, Object value) {
        if (value == null) {
            builder.append("null");
        } else if (value instanceof String) {
            appendString(builder, (String) value);
        } else if (value instanceof Number || value instanceof Boolean) {
            builder.append(value.toString());
        } else if (value instanceof Enum) {
            appendString(builder, ((Enum<?>) value).name());
        } else if (value instanceof Map) {
            appendMap(builder, (Map<?, ?>) value);
        } else if (value instanceof Iterable) {
            appendIterable(builder, (Iterable<?>) value);
        } else if (value instanceof Object[]) {
            appendIterable(builder, java.util.Arrays.asList((Object[]) value));
        } else {
            throw new IllegalArgumentException("不支持的 JSON 值类型: " + value.getClass().getName());
        }
    }

    private static void appendMap(StringBuilder builder, Map<?, ?> map) {
        builder.append('{');
        boolean first = true;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!first) {
                builder.append(',');
            }
            first = false;
            appendString(builder, String.valueOf(entry.getKey()));
            builder.append(':');
            appendJson(builder, entry.getValue());
        }
        builder.append('}');
    }

    private static void appendIterable(StringBuilder builder, Iterable<?> iterable) {
        builder.append('[');
        boolean first = true;
        for (Object item : iterable) {
            if (!first) {
                builder.append(',');
            }
            first = false;
            appendJson(builder, item);
        }
        builder.append(']');
    }

    private static void appendString(StringBuilder builder, String value) {
        builder.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"':
                    builder.append("\\\"");
                    break;
                case '\\':
                    builder.append("\\\\");
                    break;
                case '\b':
                    builder.append("\\b");
                    break;
                case '\f':
                    builder.append("\\f");
                    break;
                case '\n':
                    builder.append("\\n");
                    break;
                case '\r':
                    builder.append("\\r");
                    break;
                case '\t':
                    builder.append("\\t");
                    break;
                default:
                    if (ch < 0x20) {
                        builder.append(String.format("\\u%04x", (int) ch));
                    } else {
                        builder.append(ch);
                    }
                    break;
            }
        }
        builder.append('"');
    }
}
