package com.kdyzm.trojan.client.netty.config;

import com.kdyzm.trojan.client.netty.geo.GeoManager;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.routing.RuleEngine;
import com.kdyzm.trojan.client.netty.rules.ConfigExecutor;
import com.kdyzm.trojan.client.netty.rules.RulesStore;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

public class RoutingConfigTest {

    @Test
    public void testBeansPresent() {
        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(Config.class)) {
            assertNotNull(context.getBean(RuleEngine.class));
            assertNotNull(context.getBean(RulesStore.class));
            assertNotNull(context.getBean(GeoManager.class));
            assertNotNull(context.getBean(ConfigExecutor.class));

            //证明加载的是 src/test/resources/config.yml，而不是开发者本地的 data/config.yml
            ConfigProperties properties = context.getBean(ConfigProperties.class);
            assertEquals(Integer.valueOf(18008), properties.getSocks5Port());
            assertEquals(Integer.valueOf(18009), properties.getHttpPort());
            assertFalse(properties.isMonitorEnabled());
        }
    }
}
