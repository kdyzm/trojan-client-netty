package com.kdyzm.trojan.client.netty.rules;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class RulesWatcherTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testPollPicksUpExternalEdit() throws Exception {
        File rules = new File(tempFolder.getRoot(), "rules.yml");
        RulesStore store = new RulesStore(rules, new File(tempFolder.getRoot(), "none.txt"),
                com.kdyzm.trojan.client.netty.routing.RoutingSettings.defaults(), new RoutingRegistry());
        store.initialize();
        RulesWatcher watcher = new RulesWatcher(store);
        try {
            Thread.sleep(1100);
            Files.write(rules.toPath(),
                    ("mode: rule" + System.lineSeparator()
                            + "rules:" + System.lineSeparator()
                            + "  - \"DOMAIN,example.com,PROXY\"" + System.lineSeparator())
                            .getBytes(StandardCharsets.UTF_8));
            watcher.pollOnce();
            assertEquals(1, store.state().getRules().size());
        } finally {
            watcher.close();
        }
    }

    @Test
    public void testStartAndClose() {
        RulesStore store = new RulesStore(new File(tempFolder.getRoot(), "rules.yml"),
                new File(tempFolder.getRoot(), "none.txt"),
                com.kdyzm.trojan.client.netty.routing.RoutingSettings.defaults(), new RoutingRegistry());
        RulesWatcher watcher = new RulesWatcher(store);
        watcher.start();
        watcher.close();
        assertTrue(true);
    }
}
