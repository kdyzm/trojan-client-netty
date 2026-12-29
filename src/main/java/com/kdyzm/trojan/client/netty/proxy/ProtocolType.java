package com.kdyzm.trojan.client.netty.proxy;

/**
 * 代理节点协议类型。
 */
public enum ProtocolType {

    /**
     * 原生 Trojan 协议（由现有 Netty 出站实现）
     */
    TROJAN("trojan"),

    /**
     * VLESS 协议（经内置 sing-box 出站）
     */
    VLESS("vless"),

    /**
     * Hysteria2 协议（经内置 sing-box 出站）
     */
    HYSTERIA2("hysteria2");

    private final String wireName;

    ProtocolType(String wireName) {
        this.wireName = wireName;
    }

    /**
     * 协议的小写线缆名称（用于持久化与外部接口）。
     */
    public String wireName() {
        return wireName;
    }

    /**
     * 大小写不敏感地解析协议名，非法值抛出 IllegalArgumentException。
     */
    public static ProtocolType parse(String value) {
        if (value == null) {
            throw new IllegalArgumentException("协议类型不能为空");
        }
        String normalized = value.trim();
        for (ProtocolType type : values()) {
            if (type.wireName.equalsIgnoreCase(normalized)) {
                return type;
            }
        }
        throw new IllegalArgumentException("不支持的协议类型: " + value);
    }
}
