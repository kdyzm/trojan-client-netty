package com.kdyzm.trojan.client.netty.rules;

import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Slf4j
public class RulesWatcher implements AutoCloseable {

    private final RulesStore rulesStore;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "rules-watcher");
        thread.setDaemon(true);
        return thread;
    });

    public RulesWatcher(RulesStore rulesStore) {
        this.rulesStore = rulesStore;
    }

    public void start() {
        scheduler.scheduleWithFixedDelay(this::pollOnce, 2, 2, TimeUnit.SECONDS);
    }

    void pollOnce() {
        try {
            rulesStore.reloadIfChanged();
        } catch (Throwable error) {
            log.warn("规则热更新检查失败: {}", error.getMessage());
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
