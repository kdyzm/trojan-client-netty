package com.kdyzm.trojan.client.netty.properties;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.assertEquals;

public class DataPathsTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private ConfigProperties props() {
        return new ConfigProperties();
    }

    @Test
    public void testRelativePathsResolveUnderDataDir() {
        ConfigProperties properties = props();
        properties.setAuthenticationPath("./users.properties");
        properties.setPacFilePath("./pac.txt");
        properties.setRulesPath("./rules.yml");
        properties.setGeoipPath("./geoip.dat");
        properties.setGeositePath("./geosite.dat");
        DataPaths paths = new DataPaths(properties, tempFolder.getRoot().getAbsolutePath());

        Path base = tempFolder.getRoot().toPath();
        assertEquals(base.resolve("users.properties"), paths.usersFile());
        assertEquals(base.resolve("pac.txt"), paths.pacFile());
        assertEquals(base.resolve("rules.yml"), paths.rulesFile());
        assertEquals(base.resolve("geoip.dat"), paths.geoipFile());
        assertEquals(base.resolve("geosite.dat"), paths.geositeFile());
    }

    @Test
    public void testAbsolutePathPassesThrough() {
        ConfigProperties properties = props();
        Path outside = tempFolder.getRoot().toPath().resolve("outside-rules.yml").toAbsolutePath();
        properties.setRulesPath(outside.toString());
        DataPaths paths = new DataPaths(properties, tempFolder.getRoot().getAbsolutePath());

        assertEquals(outside.normalize(), paths.rulesFile());
    }

    @Test
    public void testBlankFallsBackToDataDir() {
        ConfigProperties properties = props();
        properties.setGeoipPath("  ");
        DataPaths paths = new DataPaths(properties, tempFolder.getRoot().getAbsolutePath());

        assertEquals(tempFolder.getRoot().toPath().toAbsolutePath().normalize(), paths.geoipFile());
    }

    @Test
    public void testParentSegmentsAreNormalized() {
        ConfigProperties properties = props();
        properties.setGeoipPath("../shared/geoip.dat");
        DataPaths paths = new DataPaths(properties, tempFolder.getRoot().getAbsolutePath());

        Path expected = tempFolder.getRoot().toPath().toAbsolutePath()
                .normalize().getParent().resolve("shared/geoip.dat").normalize();
        assertEquals(expected, paths.geoipFile());
    }

    @Test
    public void testRelativeDataDirIsMadeAbsolute() {
        ConfigProperties properties = props();
        DataPaths paths = new DataPaths(properties, "data-relative-test");
        assertEquals(Paths.get("data-relative-test").toAbsolutePath().normalize(), paths.dataDir());
    }
}
