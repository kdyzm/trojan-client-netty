package com.kdyzm.trojan.client.netty.monitor;

import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * JVM 指标 API 专用执行器：把 JMX 读取、窗口聚合与 JSON 序列化移出 Netty worker 线程，
 * 保证代理转发的 event loop 不被监控请求占用。
 *
 * 单守护线程 + 小容量有界队列；监控页每秒最多两个请求，正常情况下不会排队。
 * 队列满时直接拒绝，由 HTTP 层返回 503，绝不阻塞调用线程。
 */
@Component
public class JvmApiExecutor implements Executor, AutoCloseable {

    private static final int QUEUE_CAPACITY = 8;

    private final ThreadPoolExecutor executor;

    public JvmApiExecutor() {
        this(new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(QUEUE_CAPACITY),
                runnable -> {
                    Thread thread = new Thread(runnable, "jvm-api-executor");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy()));
    }

    JvmApiExecutor(ThreadPoolExecutor executor) {
        this.executor = executor;
    }

    @Override
    public void execute(Runnable command) throws RejectedExecutionException {
        executor.execute(command);
    }

    @PreDestroy
    @Override
    public void close() {
        executor.shutdownNow();
    }
}
