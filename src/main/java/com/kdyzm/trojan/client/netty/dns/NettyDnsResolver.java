package com.kdyzm.trojan.client.netty.dns;

import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.resolver.ResolvedAddressTypes;
import io.netty.resolver.dns.DnsNameResolver;
import io.netty.resolver.dns.DnsNameResolverBuilder;
import io.netty.resolver.dns.DnsServerAddressStream;
import io.netty.resolver.dns.DnsServerAddressStreamProvider;
import io.netty.resolver.dns.DnsServerAddresses;
import io.netty.util.concurrent.Future;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public class NettyDnsResolver implements DnsResolver, AutoCloseable {

    private final NioEventLoopGroup group;
    private final DnsNameResolver resolver;

    public NettyDnsResolver(List<InetSocketAddress> servers, long timeoutMillis,
                            int cacheTtlSeconds, boolean resolveIpv6) {
        if (timeoutMillis <= 0) {
            throw new IllegalArgumentException("DNS 超时时间必须大于 0: " + timeoutMillis);
        }
        this.group = new NioEventLoopGroup(1);
        DnsNameResolverBuilder builder = new DnsNameResolverBuilder(group.next())
                .channelType(NioDatagramChannel.class)
                .queryTimeoutMillis(timeoutMillis)
                .ttl(0, cacheTtlSeconds)
                .resolvedAddressTypes(resolveIpv6
                        ? ResolvedAddressTypes.IPV4_PREFERRED
                        : ResolvedAddressTypes.IPV4_ONLY);
        if (servers != null && !servers.isEmpty()) {
            final DnsServerAddresses addresses = DnsServerAddresses.sequential(servers);
            builder.nameServerProvider(new DnsServerAddressStreamProvider() {
                @Override
                public DnsServerAddressStream nameServerAddressStream(String hostname) {
                    return addresses.stream();
                }
            });
        }
        this.resolver = builder.build();
    }

    @Override
    public CompletableFuture<List<InetAddress>> resolve(String host) {
        CompletableFuture<List<InetAddress>> result = new CompletableFuture<>();
        resolver.resolveAll(host).addListener((Future<List<InetAddress>> future) -> {
            if (!future.isSuccess()) {
                result.completeExceptionally(future.cause());
                return;
            }
            result.complete(new ArrayList<>(future.getNow()));
        });
        return result;
    }

    @Override
    public void close() {
        resolver.close();
        group.shutdownGracefully();
    }
}
