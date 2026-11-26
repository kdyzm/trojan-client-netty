package com.kdyzm.trojan.client.netty.routing;

import com.kdyzm.trojan.client.netty.dns.DnsResolver;
import com.kdyzm.trojan.client.netty.routing.matcher.DomainMatcher;
import io.netty.util.NetUtil;
import lombok.extern.slf4j.Slf4j;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

@Slf4j
public class RuleEngine {

    private final Supplier<RoutingTable> tableSupplier;
    private final DnsResolver dnsResolver;

    public RuleEngine(Supplier<RoutingTable> tableSupplier, DnsResolver dnsResolver) {
        this.tableSupplier = tableSupplier;
        this.dnsResolver = dnsResolver;
    }

    public CompletableFuture<RoutingDecision> decide(String rawHost, int port) {
        RoutingTable table = tableSupplier.get();
        String host = DomainMatcher.normalize(rawHost);
        if (host.isEmpty()) {
            return CompletableFuture.completedFuture(defaultDecision(table));
        }
        boolean literalIp = NetUtil.isValidIpV4Address(host) || NetUtil.isValidIpV6Address(host);
        if (literalIp) {
            try {
                InetAddress address = InetAddress.getByName(host);
                RoutingDecision decision;
                try {
                    decision = evaluate(table, host, Collections.singletonList(address), true, true);
                } catch (RuntimeException e) {
                    log.warn("路由规则匹配异常，按默认策略处理: host={}, error={}", host, e.getMessage());
                    decision = defaultDecision(table);
                }
                return CompletableFuture.completedFuture(decision == null ? defaultDecision(table) : decision);
            } catch (UnknownHostException e) {
                return CompletableFuture.completedFuture(defaultDecision(table));
            }
        }

        RoutingDecision first;
        try {
            first = evaluate(table, host, null, false, false);
        } catch (RuntimeException e) {
            log.warn("路由规则匹配异常，按默认策略处理: host={}, error={}", host, e.getMessage());
            return CompletableFuture.completedFuture(defaultDecision(table));
        }
        if (first != null) {
            return CompletableFuture.completedFuture(first);
        }
        if (table.getSettings().getDomainStrategy() == DomainStrategy.AS_IS || dnsResolver == null) {
            return CompletableFuture.completedFuture(defaultDecision(table));
        }

        CompletableFuture<RoutingDecision> result = new CompletableFuture<>();
        try {
            dnsResolver.resolve(host).whenComplete((addresses, error) -> {
                if (error != null || addresses == null || addresses.isEmpty()) {
                    log.warn("DNS 解析失败，按默认策略处理: host={}, error={}", host,
                            error == null ? "empty" : error.getMessage());
                    result.complete(defaultDecision(table));
                    return;
                }
                RoutingDecision second;
                try {
                    second = evaluate(table, host, addresses, false, true);
                } catch (RuntimeException e) {
                    log.warn("路由规则匹配异常，按默认策略处理: host={}, error={}", host, e.getMessage());
                    result.complete(defaultDecision(table));
                    return;
                }
                result.complete(second == null ? defaultDecision(table) : second);
            });
        } catch (RuntimeException e) {
            log.warn("DNS 解析调用失败，按默认策略处理: host={}, error={}", host, e.getMessage());
            result.complete(defaultDecision(table));
        }
        return result;
    }

    private RoutingDecision evaluate(RoutingTable table, String host, List<InetAddress> addresses,
                                     boolean literalIp, boolean ipPhase) {
        for (CompiledRule rule : table.getRules()) {
            if (table.getSettings().getMode() == RoutingMode.DIRECT
                    && rule.getAction() != RoutingDecision.BLOCK) {
                continue;
            }
            if (rule.getType().isIpType()) {
                if (ipPhase && addresses != null) {
                    for (InetAddress address : addresses) {
                        if (rule.matchesIp(address, table.getGeoData())) {
                            return rule.getAction();
                        }
                    }
                }
            } else if (!literalIp && !ipPhase) {
                if (rule.matchesDomain(host, table.getGeoData())) {
                    return rule.getAction();
                }
            }
        }
        return null;
    }

    private RoutingDecision defaultDecision(RoutingTable table) {
        if (table.getSettings().getMode() == RoutingMode.GLOBAL) {
            return RoutingDecision.PROXY;
        }
        if (table.getSettings().getMode() == RoutingMode.DIRECT) {
            return RoutingDecision.DIRECT;
        }
        return table.getSettings().getFinalDecision();
    }
}
