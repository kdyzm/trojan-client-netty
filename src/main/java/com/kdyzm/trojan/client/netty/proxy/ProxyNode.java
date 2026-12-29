package com.kdyzm.trojan.client.netty.proxy;

import lombok.Builder;
import lombok.Getter;

/**
 * 代理节点数据模型（Trojan / VLESS / Hysteria2 共用）。
 * 使用不可变值对象 + Builder，持久化与接口层按字段名读写。
 */
@Getter
@Builder(toBuilder = true)
public final class ProxyNode {

    /**
     * 节点唯一标识
     */
    private final String id;

    /**
     * 节点展示名称
     */
    private final String name;

    /**
     * 协议类型
     */
    private final ProtocolType protocol;

    /**
     * 服务器地址（域名或 IP）
     */
    private final String server;

    /**
     * 服务器端口
     */
    private final int port;

    /**
     * 节点来源
     */
    private final NodeSource source;

    /**
     * 所属订阅 id（仅 SUBSCRIPTION 来源有值）
     */
    private final String subscriptionId;

    /**
     * 订阅内节点的稳定来源键（用于去重与刷新匹配）
     */
    private final String sourceKey;

    /**
     * 认证密码（Trojan / Hysteria2）
     */
    private final String password;

    /**
     * VLESS 用户 UUID
     */
    private final String uuid;

    /**
     * VLESS flow（如 xtls-rprx-vision）
     */
    private final String flow;

    /**
     * 传输方式（tcp / ws）
     */
    private final String transport;

    /**
     * 传输层安全方式（tls / reality / none）
     */
    private final String security;

    /**
     * SNI
     */
    private final String sni;

    /**
     * TLS 指纹
     */
    private final String fingerprint;

    /**
     * Reality 公钥
     */
    private final String publicKey;

    /**
     * Reality shortId
     */
    private final String shortId;

    /**
     * 是否跳过证书校验（对 Reality 无效但允许字段存在）
     */
    private final boolean allowInsecure;

    /**
     * WebSocket 路径
     */
    private final String wsPath;

    /**
     * WebSocket Host 头
     */
    private final String wsHost;

    /**
     * Hysteria2 混淆类型
     */
    private final String obfsType;

    /**
     * Hysteria2 混淆密码
     */
    private final String obfsPassword;

    /**
     * 上行带宽限制（Mbps）
     */
    private final Integer upMbps;

    /**
     * 下行带宽限制（Mbps）
     */
    private final Integer downMbps;

    /**
     * 端口跳跃范围（如 35000-39000）
     */
    private final String portHopping;

    /**
     * 证书 SHA-256 固定值
     */
    private final String pinSha256;

    /**
     * TLS ALPN 列表（规范化为逗号分隔字符串，如 h2,http/1.1）
     */
    private final String alpn;
}
