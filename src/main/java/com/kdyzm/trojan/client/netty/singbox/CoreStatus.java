package com.kdyzm.trojan.client.netty.singbox;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * sing-box 内核运行状态快照（不可变）。
 */
@Getter
@AllArgsConstructor
public class CoreStatus {

    /**
     * 内核状态：
     * NOT_REQUIRED 当前无需内核（原生节点或内核已关闭）；STOPPED 已停止；
     * STARTING 启动中；RUNNING 运行中；FAILED 启动/运行失败。
     */
    public enum State {
        NOT_REQUIRED,
        STOPPED,
        STARTING,
        RUNNING,
        FAILED
    }

    private final State state;

    private final String platformId;

    private final String binaryPath;

    private final String version;

    private final String error;

    private final Integer localPort;
}
