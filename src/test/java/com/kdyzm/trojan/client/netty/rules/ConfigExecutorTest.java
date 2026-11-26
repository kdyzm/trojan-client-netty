package com.kdyzm.trojan.client.netty.rules;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ConfigExecutorTest {

    @Test
    public void testSubmitRunsAndCallsBack() throws Exception {
        ConfigExecutor executor = new ConfigExecutor();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> value = new AtomicReference<>();
        try {
            boolean accepted = executor.submit(() -> "ok", Runnable::run,
                    result -> { value.set(result); done.countDown(); },
                    error -> done.countDown());
            assertTrue(accepted);
            assertTrue(done.await(2, TimeUnit.SECONDS));
            assertEquals("ok", value.get());
        } finally {
            executor.destroy();
        }
    }

    @Test
    public void testBusyRejectsConcurrentSubmit() throws Exception {
        ConfigExecutor executor = new ConfigExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            assertTrue(executor.submit(() -> { started.countDown(); release.await(2, TimeUnit.SECONDS); return null; },
                    Runnable::run, result -> { }, error -> { }));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertFalse(executor.submit(() -> null, Runnable::run, result -> { }, error -> { }));
            release.countDown();
        } finally {
            executor.destroy();
        }
    }

    @Test
    public void testSubmitAndWaitReturnsValue() throws Exception {
        ConfigExecutor executor = new ConfigExecutor();
        try {
            assertEquals("done", executor.submitAndWait(() -> "done", 2000));
        } finally {
            executor.destroy();
        }
    }

    @Test
    public void testSubmitAndWaitTimeoutCancelsRunningTask() throws Exception {
        ConfigExecutor executor = new ConfigExecutor();
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean(false);
        try {
            try {
                executor.submitAndWait(() -> {
                    started.countDown();
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException e) {
                        interrupted.set(true);
                        throw e;
                    }
                    return "late";
                }, 100);
                fail("expected TimeoutException");
            } catch (TimeoutException expected) {
                // 超时后应取消正在执行的任务
            }
            assertTrue(started.await(2, TimeUnit.SECONDS));
            long deadline = System.currentTimeMillis() + 2000;
            while (!interrupted.get() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(interrupted.get());
        } finally {
            executor.destroy();
        }
    }
}
