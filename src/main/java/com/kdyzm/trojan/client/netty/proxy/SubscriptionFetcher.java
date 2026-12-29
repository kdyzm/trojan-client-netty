package com.kdyzm.trojan.client.netty.proxy;

import java.io.IOException;

/**
 * 订阅内容拉取抽象：由实现方负责网络下载，返回订阅原始文本（纯文本链接或 Base64）。
 */
public interface SubscriptionFetcher {

    /**
     * 拉取订阅内容；网络或响应错误抛出 IOException。
     */
    String fetch(String url) throws IOException;
}
