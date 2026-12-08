package com.kdyzm.trojan.client.netty.monitor;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertTrue;

public class JvmApiExecutorTest {

    @Test
    public void testExecutesSubmittedTask() throws Exception {
        JvmApiExecutor executor = new JvmApiExecutor();
        CountDownLatch latch = new CountDownLatch(1);
        try {
            executor.execute(latch::countDown);
            assertTrue(latch.await(2, TimeUnit.SECONDS));
        } finally {
            executor.close();
        }
    }

    @Test(expected = RejectedExecutionException.class)
    public void testRejectsAfterClose() {
        JvmApiExecutor executor = new JvmApiExecutor();
        executor.close();
        executor.execute(() -> { });
    }
}
