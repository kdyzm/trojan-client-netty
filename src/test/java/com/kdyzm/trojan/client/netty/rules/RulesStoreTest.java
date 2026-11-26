package com.kdyzm.trojan.client.netty.rules;

import com.kdyzm.trojan.client.netty.geo.GeoData;
import com.kdyzm.trojan.client.netty.routing.RoutingDecision;
import com.kdyzm.trojan.client.netty.routing.RoutingMode;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class RulesStoreTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File write(File file, String content) throws Exception {
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private RoutingSettings bootstrap(String mode) {
        return RoutingSettings.parse(mode, "direct", "as-is", RoutingSettings.defaults());
    }

    @Test
    public void testMigratePacSortedByDomainLength() throws Exception {
        File pac = write(tempFolder.newFile("pac.txt"),
                "example.com:1" + System.lineSeparator()
                        + "www.example.com:-1" + System.lineSeparator()
                        + "baidu.com:0" + System.lineSeparator());
        File rules = new File(tempFolder.getRoot(), "rules.yml");
        RoutingRegistry registry = new RoutingRegistry();
        RulesStore store = new RulesStore(rules, pac, bootstrap("pac"), registry);
        store.initialize();

        assertTrue(rules.exists());
        assertEquals(RoutingMode.RULE, store.currentSettings().getMode());
        assertEquals("www.example.com", store.state().getRules().get(0).getValue());
        assertEquals(RoutingDecision.BLOCK, store.state().getRules().get(0).getAction());
        assertEquals("example.com", store.state().getRules().get(1).getValue());
    }

    @Test
    public void testMigratePacSkipsEmptyAfterDotStrip() throws Exception {
        File pac = write(tempFolder.newFile("pac.txt"),
                ".:1" + System.lineSeparator()
                        + "..:0" + System.lineSeparator()
                        + "example.com:1" + System.lineSeparator()
                        + "baidu.com:0" + System.lineSeparator());
        File rules = new File(tempFolder.getRoot(), "rules.yml");
        RulesStore store = new RulesStore(rules, pac, bootstrap("pac"), new RoutingRegistry());
        store.initialize();

        assertTrue(rules.exists());
        assertEquals(2, store.state().getRules().size());
        assertEquals("example.com", store.state().getRules().get(0).getValue());
        assertEquals("baidu.com", store.state().getRules().get(1).getValue());
    }

    @Test
    public void testSaveRoundTripWithRegex() throws Exception {
        File rules = new File(tempFolder.getRoot(), "rules.yml");
        RoutingRegistry registry = new RoutingRegistry();
        RulesStore store = new RulesStore(rules, new File(tempFolder.getRoot(), "none.txt"),
                bootstrap("rule"), registry);
        store.initialize();

        store.save("DOMAIN-REGEX,^.*[.]cn$,DIRECT" + System.lineSeparator(), store.currentSettings());
        assertEquals(1, store.state().getRules().size());
        assertEquals(RoutingDecision.DIRECT, store.state().getRules().get(0).getAction());

        RoutingRegistry registry2 = new RoutingRegistry();
        RulesStore store2 = new RulesStore(rules, new File(tempFolder.getRoot(), "none.txt"),
                bootstrap("rule"), registry2);
        store2.initialize();
        assertEquals("^.*[.]cn$", store2.state().getRules().get(0).getValue());
        assertEquals(RoutingDecision.DIRECT, store2.state().getRules().get(0).getAction());
    }

    @Test
    public void testInvalidSaveLeavesFileUntouched() throws Exception {
        File rules = new File(tempFolder.getRoot(), "rules.yml");
        RoutingRegistry registry = new RoutingRegistry();
        RulesStore store = new RulesStore(rules, new File(tempFolder.getRoot(), "none.txt"),
                bootstrap("rule"), registry);
        store.initialize();
        String before = new String(Files.readAllBytes(rules.toPath()), StandardCharsets.UTF_8);

        try {
            store.save("NOT-A-TYPE,example.com,PROXY", store.currentSettings());
            fail("expected save to reject invalid rule");
        } catch (RuntimeException expected) {
            assertNotNull(expected.getMessage());
        }
        String after = new String(Files.readAllBytes(rules.toPath()), StandardCharsets.UTF_8);
        assertEquals(before, after);
    }

    @Test
    public void testReloadIfChanged() throws Exception {
        File rules = new File(tempFolder.getRoot(), "rules.yml");
        RulesStore store = new RulesStore(rules, new File(tempFolder.getRoot(), "none.txt"),
                bootstrap("rule"), new RoutingRegistry());
        store.initialize();
        assertEquals(0, store.state().getRules().size());

        Thread.sleep(1100);
        write(rules, "mode: rule" + System.lineSeparator()
                + "final: direct" + System.lineSeparator()
                + "domainStrategy: as-is" + System.lineSeparator()
                + "rules:" + System.lineSeparator()
                + "  - \"DOMAIN,example.com,PROXY\"" + System.lineSeparator());
        assertTrue(store.reloadIfChanged());
        assertEquals(1, store.state().getRules().size());
    }

    @Test
    public void testMalformedReloadKeepsOldRules() throws Exception {
        File rules = new File(tempFolder.getRoot(), "rules.yml");
        RulesStore store = new RulesStore(rules, new File(tempFolder.getRoot(), "none.txt"),
                bootstrap("rule"), new RoutingRegistry());
        store.initialize();
        store.save("DOMAIN,example.com,PROXY", store.currentSettings());

        Thread.sleep(1100);
        write(rules, "rules:" + System.lineSeparator() + "  - \"NOT-A-TYPE,x,PROXY\"" + System.lineSeparator());
        assertFalse(store.reloadIfChanged());
        assertEquals(1, store.state().getRules().size());
        assertNotNull(store.state().getError());
    }

    @Test
    public void testReloadTruncatedFileKeepsOldRules() throws Exception {
        File rules = new File(tempFolder.getRoot(), "rules.yml");
        RulesStore store = new RulesStore(rules, new File(tempFolder.getRoot(), "none.txt"),
                bootstrap("rule"), new RoutingRegistry());
        store.initialize();
        store.save("DOMAIN,example.com,BLOCK", store.currentSettings());

        Thread.sleep(1100);
        write(rules, "mode: rule" + System.lineSeparator()
                + "final: direct" + System.lineSeparator()
                + "domainStrategy: as-is" + System.lineSeparator());
        assertFalse(store.reloadIfChanged());
        assertEquals(1, store.state().getRules().size());
        assertEquals(RoutingDecision.BLOCK, store.state().getRules().get(0).getAction());
        assertNotNull(store.state().getError());
    }

    @Test
    public void testRegistryPublishesRulesAndGeo() {
        RoutingRegistry registry = new RoutingRegistry();
        registry.rebuildRules(
                Arrays.asList(com.kdyzm.trojan.client.netty.routing.RuleParser.parse("DOMAIN,example.com,PROXY")),
                bootstrap("rule"));
        assertEquals(1, registry.current().getRules().size());

        GeoData geo = new GeoData(Collections.emptyMap(), Collections.emptyMap());
        registry.rebuildGeo(geo);
        assertSame(geo, registry.current().getGeoData());
        assertEquals(1, registry.current().getRules().size());

        registry.rebuildRules(
                Arrays.asList(com.kdyzm.trojan.client.netty.routing.RuleParser.parse("DOMAIN,foo.com,DIRECT")),
                bootstrap("rule"));
        assertSame(geo, registry.current().getGeoData());
        assertEquals(1, registry.current().getRules().size());
    }
}
