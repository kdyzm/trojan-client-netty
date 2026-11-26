package com.kdyzm.trojan.client.netty.rules;

import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@Slf4j
public class ConfigExecutor {

    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "config-executor");
        thread.setDaemon(true);
        return thread;
    });

    private final AtomicBoolean busy = new AtomicBoolean(false);

    public <T> boolean submit(Callable<T> task, Executor callbackExecutor,
                              Consumer<T> onSuccess, Consumer<Throwable> onFailure) {
        if (!busy.compareAndSet(false, true)) {
            return false;
        }
        try {
            executor.submit(() -> {
                try {
                    T result = task.call();
                    callbackExecutor.execute(() -> onSuccess.accept(result));
                } catch (Throwable error) {
                    callbackExecutor.execute(() -> onFailure.accept(error));
                } finally {
                    busy.set(false);
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            busy.set(false);
            return false;
        }
    }

    public <T> T submitAndWait(Callable<T> task, long timeoutMillis) throws Exception {
        Future<T> future = executor.submit(task);
        try {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw e;
        }
    }

    public void destroy() {
        executor.shutdownNow();
    }
}
