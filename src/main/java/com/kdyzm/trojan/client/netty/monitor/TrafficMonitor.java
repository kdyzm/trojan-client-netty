package com.kdyzm.trojan.client.netty.monitor;

import io.netty.channel.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 活跃连接注册表（Spring 单例）：每连接一个 TrafficCounter。
 * 线程安全：IO 线程注册/移除/打点，监控 API 线程查询快照。
 *
 * @author kdyzm
 * @date 2026-09-09
 */
@Component
@Slf4j
public class TrafficMonitor {

    private final AtomicLong idGenerator = new AtomicLong();

    private final ConcurrentHashMap<Long, TrafficCounter> counters = new ConcurrentHashMap<>();

    /** 当前经过本地代理端口的客户端 channel；用于切换节点时统一断开让客户端重连 */
    private final Set<Channel> clientChannels = ConcurrentHashMap.newKeySet();

    /**
     * 分配全局递增 id、注册并返回计数器（在客户端 channel 的 eventLoop 上调用）
     */
    public TrafficCounter createCounter(String src) {
        TrafficCounter counter = new TrafficCounter(idGenerator.incrementAndGet(), src,
                System.currentTimeMillis());
        counters.put(counter.getId(), counter);
        return counter;
    }

    /**
     * 移除连接（channelInactive 调用；幂等）
     */
    public void removeCounter(long id) {
        counters.remove(id);
    }

    /**
     * 全部已设目标连接的快照列表（新 ArrayList 拷贝，不保证顺序）
     */
    public List<ConnectionSnapshot> snapshot() {
        List<ConnectionSnapshot> result = new ArrayList<>(counters.size());
        for (TrafficCounter counter : counters.values()) {
            ConnectionSnapshot snapshot = counter.snapshot();
            if (snapshot != null) {
                result.add(snapshot);
            }
        }
        return result;
    }

    /** 当前注册连接数（测试/统计辅助） */
    public int size() {
        return counters.size();
    }

    /**
     * 注册本地代理客户端连接；channel 关闭时自动注销。
     */
    public void registerChannel(Channel channel) {
        if (channel == null) {
            return;
        }
        clientChannels.add(channel);
        channel.closeFuture().addListener(future -> clientChannels.remove(channel));
    }

    /** 注销客户端连接（幂等） */
    public void unregisterChannel(Channel channel) {
        if (channel != null) {
            clientChannels.remove(channel);
        }
    }

    /**
     * 关闭当前所有经过本地代理端口的客户端连接（含 DIRECT 与 PROXY），让客户端重连后使用新节点。
     * 不涉及监控管理端口（管理连接不经过 ConnectionTrafficHandler，不会注册到此处）。
     *
     * @return 触发关闭的连接数量
     */
    public int closeAllConnections() {
        List<Channel> snapshot = new ArrayList<>(clientChannels);
        int closed = 0;
        for (Channel channel : snapshot) {
            if (channel.isOpen()) {
                channel.close();
                closed++;
            }
        }
        return closed;
    }
}
