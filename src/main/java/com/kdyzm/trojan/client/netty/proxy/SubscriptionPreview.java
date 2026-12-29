package com.kdyzm.trojan.client.netty.proxy;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 订阅预览结果：不落盘，仅返回统计与节点/不可解析行信息供导入弹框勾选。
 */
@Getter
@AllArgsConstructor
public final class SubscriptionPreview {

    /**
     * 有效行总数（受支持节点数 + 不可解析行数）
     */
    private final int total;

    /**
     * 可导入节点数
     */
    private final int supported;

    /**
     * 按协议（VLESS 细分传输/安全方式）聚合的统计组
     */
    private final List<PreviewGroup> groups;

    /**
     * 可导入节点列表
     */
    private final List<PreviewNode> nodes;

    /**
     * 不可解析行列表
     */
    private final List<ParsedSubscription.UnsupportedLine> unsupported;

    /**
     * 协议统计分组。
     */
    @Getter
    @AllArgsConstructor
    public static final class PreviewGroup {

        /**
         * 协议类型
         */
        private final ProtocolType protocol;

        /**
         * 该分组节点数量
         */
        private final int count;

        /**
         * 分组明细（如 Reality/TCP、TLS/WS、QUIC、TLS）
         */
        private final String detail;
    }

    /**
     * 可导入节点预览项。
     */
    @Getter
    @AllArgsConstructor
    public static final class PreviewNode {

        /**
         * 订阅内稳定来源键（与导入请求 nodeKeys 对应）
         */
        private final String key;

        /**
         * 节点名称
         */
        private final String name;

        /**
         * 协议类型
         */
        private final ProtocolType protocol;

        /**
         * 服务器地址
         */
        private final String server;

        /**
         * 服务器端口
         */
        private final int port;

        /**
         * 传输/安全摘要（如 Reality · Vision、TLS · WS、QUIC · 端口跳跃）
         */
        private final String summary;
    }
}
