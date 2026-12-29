package com.kdyzm.trojan.client.netty.config;

import com.kdyzm.trojan.client.netty.dns.DnsResolver;
import com.kdyzm.trojan.client.netty.dns.NettyDnsResolver;
import com.kdyzm.trojan.client.netty.geo.GeoDownloader;
import com.kdyzm.trojan.client.netty.geo.GeoDownloadSettingsStore;
import com.kdyzm.trojan.client.netty.geo.GeoHistoryStore;
import com.kdyzm.trojan.client.netty.geo.GeoManager;
import com.kdyzm.trojan.client.netty.geo.HttpGeoDownloader;
import com.kdyzm.trojan.client.netty.monitor.NodeApiExecutor;
import com.kdyzm.trojan.client.netty.monitor.TrafficMonitor;
import com.kdyzm.trojan.client.netty.outbound.OutboundManager;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.properties.DataPaths;
import com.kdyzm.trojan.client.netty.proxy.HttpSubscriptionFetcher;
import com.kdyzm.trojan.client.netty.proxy.NodeService;
import com.kdyzm.trojan.client.netty.proxy.NodeStore;
import com.kdyzm.trojan.client.netty.proxy.ProxyCodecRegistry;
import com.kdyzm.trojan.client.netty.proxy.SubscriptionFetcher;
import com.kdyzm.trojan.client.netty.proxy.SubscriptionParser;
import com.kdyzm.trojan.client.netty.proxy.SubscriptionService;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.routing.RuleEngine;
import com.kdyzm.trojan.client.netty.rules.ConfigExecutor;
import com.kdyzm.trojan.client.netty.rules.RoutingRegistry;
import com.kdyzm.trojan.client.netty.rules.RulesStore;
import com.kdyzm.trojan.client.netty.rules.RulesWatcher;
import com.kdyzm.trojan.client.netty.singbox.CoreSettingsStore;
import com.kdyzm.trojan.client.netty.singbox.SingBoxBinaryManager;
import com.kdyzm.trojan.client.netty.singbox.SingBoxCoreManager;
import com.kdyzm.trojan.client.netty.web.NodeApiHandler;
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

    @Bean
    public NodeStore nodeStore(DataPaths dataPaths) {
        NodeStore store = new NodeStore(dataPaths.nodesFile());
        store.load();
        return store;
    }

    @Bean
    public CoreSettingsStore coreSettingsStore(DataPaths dataPaths) {
        return new CoreSettingsStore(dataPaths.coreSettingsFile());
    }

    @Bean
    public SingBoxBinaryManager singBoxBinaryManager(DataPaths dataPaths, CoreSettingsStore coreSettingsStore,
                                                     GeoDownloadSettingsStore geoDownloadSettingsStore,
                                                     GeoDownloader geoDownloader) {
        return new SingBoxBinaryManager(dataPaths, coreSettingsStore, geoDownloadSettingsStore, geoDownloader);
    }

    @Bean(destroyMethod = "close")
    public SingBoxCoreManager singBoxCoreManager(DataPaths dataPaths, SingBoxBinaryManager singBoxBinaryManager,
                                                 ConfigProperties properties) {
        return new SingBoxCoreManager(dataPaths, singBoxBinaryManager, properties, ProcessBuilder::start);
    }

    /**
     * 同一 OutboundManager bean 同时作为 OutboundRouter 与 ActiveNodeSwitcher 注入。
     */
    @Bean
    public OutboundManager outboundRouter(ConfigProperties properties, NodeStore nodeStore,
                                          SingBoxCoreManager singBoxCoreManager,
                                          TrafficMonitor trafficMonitor) {
        return new OutboundManager(properties, nodeStore, singBoxCoreManager, null,
                trafficMonitor::closeAllConnections);
    }

    @Bean
    public NodeService nodeService(NodeStore nodeStore, OutboundManager outboundManager,
                                   ConfigProperties properties) {
        return new NodeService(nodeStore, outboundManager, properties);
    }

    @Bean
    public SubscriptionFetcher subscriptionFetcher(GeoDownloader geoDownloader,
                                                   GeoDownloadSettingsStore geoDownloadSettingsStore) {
        return new HttpSubscriptionFetcher(geoDownloader, geoDownloadSettingsStore);
    }

    @Bean
    public SubscriptionService subscriptionService(NodeStore nodeStore, NodeService nodeService,
                                                   SubscriptionFetcher subscriptionFetcher) {
        return new SubscriptionService(nodeStore, nodeService, subscriptionFetcher,
                new SubscriptionParser(new ProxyCodecRegistry()));
    }

    @Bean
    public NodeApiHandler nodeApiHandler(NodeService nodeService, SubscriptionService subscriptionService,
                                         OutboundManager outboundManager,
                                         SingBoxBinaryManager singBoxBinaryManager,
                                         CoreSettingsStore coreSettingsStore,
                                         NodeApiExecutor nodeApiExecutor) {
        return new NodeApiHandler(nodeService, subscriptionService, outboundManager,
                singBoxBinaryManager, coreSettingsStore, nodeApiExecutor);
    }
}
