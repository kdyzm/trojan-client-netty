package com.kdyzm.trojan.client.netty.proxy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 订阅节点来源键计算：仅基于连接身份字段（不含名称与 id）生成稳定 key。
 */
public final class SourceKeys {

    private SourceKeys() {
    }

    /**
     * 按固定顺序拼接连接身份字段：protocol、server（小写）、port、凭据及协议语义字段（含 alpn）。
     * 字段使用换行分隔，名称与 id 不参与；字段内的反斜杠与换行会转义，避免字段组合产生歧义。
     */
    public static String canonical(ProxyNode node) {
        if (node == null) {
            throw new IllegalArgumentException("节点不能为空");
        }
        ProtocolType protocol = node.getProtocol();
        if (protocol == null) {
            throw new IllegalArgumentException("节点协议不能为空");
        }
        List<String> fields = new ArrayList<>();
        fields.add(protocol.wireName());
        fields.add(node.getServer() == null ? "" : node.getServer().trim().toLowerCase(Locale.ROOT));
        fields.add(String.valueOf(node.getPort()));
        switch (protocol) {
            case VLESS:
                // 凭据：uuid
                fields.add(escape(node.getUuid()));
                fields.add(escape(node.getFlow()));
                fields.add(escape(node.getTransport()));
                fields.add(escape(node.getSecurity()));
                fields.add(escape(node.getSni()));
                fields.add(escape(node.getPublicKey()));
                fields.add(escape(node.getShortId()));
                fields.add(escape(node.getFingerprint()));
                fields.add(escape(node.getWsPath()));
                fields.add(escape(node.getWsHost()));
                fields.add(String.valueOf(node.isAllowInsecure()));
                fields.add(escape(node.getAlpn()));
                break;
            case HYSTERIA2:
                // 凭据：password
                fields.add(escape(node.getPassword()));
                fields.add(escape(node.getSni()));
                fields.add(String.valueOf(node.isAllowInsecure()));
                fields.add(escape(node.getObfsType()));
                fields.add(escape(node.getObfsPassword()));
                fields.add(escape(node.getPortHopping()));
                fields.add(escape(node.getPinSha256()));
                fields.add(node.getUpMbps() == null ? "" : String.valueOf(node.getUpMbps()));
                fields.add(node.getDownMbps() == null ? "" : String.valueOf(node.getDownMbps()));
                fields.add(escape(node.getAlpn()));
                break;
            case TROJAN:
                // 凭据：password
                fields.add(escape(node.getPassword()));
                fields.add(escape(node.getSni()));
                fields.add(String.valueOf(node.isAllowInsecure()));
                fields.add(escape(node.getAlpn()));
                break;
            default:
                throw new IllegalArgumentException("不支持的节点协议: " + protocol);
        }
        return String.join("\n", fields);
    }

    /**
     * 计算来源键：第 1 个出现（occurrenceIndex=0）为 "sha256:" + 小写十六进制摘要，
     * 后续出现依次追加 "#2"、"#3"。
     */
    public static String compute(ProxyNode node, int occurrenceIndex) {
        if (occurrenceIndex < 0) {
            throw new IllegalArgumentException("出现序号不能为负数");
        }
        String key = "sha256:" + hex(sha256(canonical(node)));
        if (occurrenceIndex == 0) {
            return key;
        }
        return key + "#" + (occurrenceIndex + 1);
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\') {
                builder.append("\\\\");
            } else if (c == '\n') {
                builder.append("\\n");
            } else if (c == '\r') {
                builder.append("\\r");
            } else {
                builder.append(c);
            }
        }
        return builder.toString();
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JVM 不支持 SHA-256", e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            builder.append(Character.forDigit((b >> 4) & 0x0f, 16));
            builder.append(Character.forDigit(b & 0x0f, 16));
        }
        return builder.toString();
    }
}
