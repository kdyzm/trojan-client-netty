package com.kdyzm.trojan.client.netty.dns;

import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public interface DnsResolver {

    CompletableFuture<List<InetAddress>> resolve(String host);
}
