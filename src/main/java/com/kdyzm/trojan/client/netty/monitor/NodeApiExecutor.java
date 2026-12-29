package com.kdyzm.trojan.client.netty.monitor;

import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 节点/订阅/内核管理 API 专用执行器：把 nodes.yml 写入、订阅拉取、sing-box 启动与切换
 * 移出 Netty worker 线程，保证代理转发的 event loop 不被管理请求阻塞；单线程同时保证
 * 节点与订阅写操作串行执行，避免并发切换产生多个内核进程。
 *
 * 单守护线程 + 小容量有界队列；队列满或已关闭时直接拒绝，由 HTTP 层返回 503，绝不阻塞调用线程。
 */
@Component
public class NodeApiExecutor implements Executor, AutoCloseable {

    private static final int QUEUE_CAPACITY = 8;

    private final ThreadPoolExecutor executor;

    public NodeApiExecutor() {
        this(new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(QUEUE_CAPACITY),
                runnable -> {
                    Thread thread = new Thread(runnable, "node-api-executor");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy()));
    }

    NodeApiExecutor(ThreadPoolExecutor executor) {
        this.executor = executor;
    }

    @Override
    public void execute(Runnable command) throws RejectedExecutionException {
        executor.execute(command);
    }

    /**
     * 提交管理任务；队列满或执行器已关闭时抛出 RejectedExecutionException，绝不阻塞调用线程。
     */
    public void submit(Runnable command) throws RejectedExecutionException {
        executor.execute(command);
    }

    @PreDestroy
    @Override
    public void close() {
        executor.shutdownNow();
    }
}
