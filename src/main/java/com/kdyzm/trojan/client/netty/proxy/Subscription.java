package com.kdyzm.trojan.client.netty.proxy;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

/**
 * 订阅配置记录：仅保存订阅元信息，不包含订阅内容与节点列表。
 */
@Getter
@Builder(toBuilder = true)
@AllArgsConstructor
public final class Subscription {

    /**
     * 订阅唯一标识
     */
    private final String id;

    /**
     * 订阅展示名称
     */
    private final String name;

    /**
     * 订阅链接（可能包含 token，日志与接口输出需脱敏）
     */
    private final String url;

    /**
     * 最后更新时间（毫秒时间戳）
     */
    private final long updatedAt;

    /**
     * 最后一次拉取/解析失败的原因，成功时为 null
     */
    private final String lastError;
}
