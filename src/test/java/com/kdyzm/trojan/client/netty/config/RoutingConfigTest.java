package com.kdyzm.trojan.client.netty.config;

import com.kdyzm.trojan.client.netty.geo.GeoManager;
import com.kdyzm.trojan.client.netty.routing.RuleEngine;
import com.kdyzm.trojan.client.netty.rules.ConfigExecutor;
import com.kdyzm.trojan.client.netty.rules.RulesStore;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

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
        }
    }
}
