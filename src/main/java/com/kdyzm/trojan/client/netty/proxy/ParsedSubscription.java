package com.kdyzm.trojan.client.netty.proxy;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 订阅内容解析结果：成功节点、不可解析行与有效行数。
 */
@Getter
@AllArgsConstructor
public final class ParsedSubscription {

    /**
     * 成功解析的节点（已写入 sourceKey 且 source=SUBSCRIPTION）
     */
    private final List<ProxyNode> nodes;

    /**
     * 不可解析的行
     */
    private final List<UnsupportedLine> unsupported;

    /**
     * 忽略空行与 `#` 注释行后的有效行数
     */
    private final int totalLines;

    /**
     * 不可解析行信息。
     */
    @Getter
    @AllArgsConstructor
    public static final class UnsupportedLine {

        /**
         * 原始内容中的行号（从 1 开始，包含空行与注释行）
         */
        private final int lineNumber;

        /**
         * 该行 scheme（小写；缺少 scheme 时为空字符串）
         */
        private final String scheme;

        /**
         * 不可解析原因（中文）
         */
        private final String reason;
    }
}
