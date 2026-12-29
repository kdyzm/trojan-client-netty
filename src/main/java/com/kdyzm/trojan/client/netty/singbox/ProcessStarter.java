package com.kdyzm.trojan.client.netty.singbox;

import java.io.IOException;

/**
 * 进程启动器抽象：默认实现为 {@code ProcessBuilder::start}，测试可注入 fake。
 */
@FunctionalInterface
public interface ProcessStarter {

    Process start(ProcessBuilder builder) throws IOException;
}
