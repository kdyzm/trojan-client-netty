package com.kdyzm.trojan.client.netty.singbox;

import com.kdyzm.trojan.client.netty.proxy.ProxyNode;

import java.io.IOException;

/**
 * sing-box 运行期抽象：供出站层启动/切换/停止内核并查询状态，便于测试注入 fake 实现。
 */
public interface SingBoxRuntime {

    /**
     * 确保内核可用并启动一个新实例（不改变当前激活实例，直到 activate 调用）。
     * 启动或就绪检测失败时销毁进程并抛出 IOException。
     */
    SingBoxInstance launch(ProxyNode node) throws IOException;

    /**
     * 激活指定实例为当前实例，并停止此前的当前实例进程。
     */
    void activate(SingBoxInstance instance);

    /**
     * 停止当前实例并更新状态为 STOPPED。
     */
    void stopCurrent();

    /**
     * 丢弃指定实例：停止该实例对应进程并清理其未激活状态，不影响旧的当前实例；
     * 若 instance 正好是当前实例则安全停止并清空当前状态。重复调用应无副作用。
     */
    void discard(SingBoxInstance instance);

    /**
     * 返回当前状态快照，不返回 null。
     */
    CoreStatus status();
}
