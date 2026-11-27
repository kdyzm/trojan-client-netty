package com.kdyzm.trojan.client.netty.config;

import com.kdyzm.trojan.client.netty.dns.DnsResolver;
import com.kdyzm.trojan.client.netty.dns.NettyDnsResolver;
import com.kdyzm.trojan.client.netty.geo.GeoDownloader;
import com.kdyzm.trojan.client.netty.geo.GeoDownloadSettingsStore;
import com.kdyzm.trojan.client.netty.geo.GeoHistoryStore;
import com.kdyzm.trojan.client.netty.geo.GeoManager;
import com.kdyzm.trojan.client.netty.geo.HttpGeoDownloader;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.properties.DataPaths;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.routing.RuleEngine;
import com.kdyzm.trojan.client.netty.rules.ConfigExecutor;
import com.kdyzm.trojan.client.netty.rules.RoutingRegistry;
import com.kdyzm.trojan.client.netty.rules.RulesStore;
import com.kdyzm.trojan.client.netty.rules.RulesWatcher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RoutingConfig {

    @Bean
    public RoutingRegistry routingRegistry() {
        return new RoutingRegistry();
    }

    @Bean(destroyMethod = "destroy")
    public ConfigExecutor configExecutor() {
        return new ConfigExecutor();
    }

    @Bean(destroyMethod = "close")
    public NettyDnsResolver dnsResolver(ConfigProperties properties) {
        return new NettyDnsResolver(properties.getDnsServerAddresses(),
                properties.getDnsTimeoutMillis(), properties.getDnsCacheTtlSeconds(),
                properties.isDnsResolveIpv6());
    }

    @Bean
    public RuleEngine ruleEngine(RoutingRegistry registry, DnsResolver dnsResolver) {
        return new RuleEngine(registry::current, dnsResolver);
    }

    @Bean
    public RulesStore rulesStore(ConfigProperties properties, RoutingRegistry registry, DataPaths dataPaths) {
        RoutingSettings fallback = RoutingSettings.parse(properties.getProxyMode(), "direct", "as-is",
                RoutingSettings.defaults());
        RoutingSettings bootstrap = RoutingSettings.parse(properties.getRoutingMode(),
                properties.getRoutingFinal(), properties.getRoutingDomainStrategy(), fallback);
        return new RulesStore(dataPaths.rulesFile().toFile(),
                dataPaths.pacFile().toFile(), bootstrap, registry);
    }

    @Bean
    public GeoDownloader geoDownloader(ConfigProperties properties,
                                       GeoDownloadSettingsStore settingsStore) {
        return new HttpGeoDownloader(10000, properties.getGeoDownloadTimeoutMillis(),
                properties, settingsStore);
    }

    @Bean(destroyMethod = "close")
    public GeoManager geoManager(ConfigProperties properties, DataPaths dataPaths, RoutingRegistry registry,
                                 ConfigExecutor configExecutor, GeoDownloader geoDownloader,
                                 GeoDownloadSettingsStore settingsStore, GeoHistoryStore historyStore) {
        return new GeoManager(properties, dataPaths, registry, configExecutor, geoDownloader,
                settingsStore, historyStore);
    }

    @Bean(destroyMethod = "close")
    public RulesWatcher rulesWatcher(RulesStore rulesStore) {
        return new RulesWatcher(rulesStore);
    }
}
