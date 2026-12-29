package com.kdyzm.trojan.client.netty.outbound;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelPromise;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.proxy.Socks5ProxyHandler;
import io.netty.resolver.NoopAddressResolverGroup;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GenericFutureListener;

import java.io.IOException;
import java.net.InetSocketAddress;

/**
 * sing-box 出站：连接本机 sing-box 的 SOCKS5 入站端口，并在 SOCKS5 CONNECT 请求中
 * 原样传递目标域名。使用未解析目标地址 + NoopAddressResolverGroup 避免本地 DNS 解析，
 * 由 sing-box 内核按节点配置解析域名并完成远端连接；握手成功后进入双向透传。
 */
public class SingBoxOutbound implements Outbound {

    private static final String LOCAL_HOST = "127.0.0.1";

    /**
     * 本地 SOCKS5 代理握手超时（毫秒）：需覆盖 sing-box 上游建连与 QUIC/TLS 握手
     * （Hysteria2 首次握手/端口跳跃可能需要数秒），不能用 2s 的 TCP 连接超时。
     */
    private static final long PROXY_HANDSHAKE_TIMEOUT_MILLIS = 10000L;

    private final String nodeId;

    private final String nodeName;

    private final int localPort;

    public SingBoxOutbound(String nodeId, String nodeName, int localPort) {
        this.nodeId = nodeId;
        this.nodeName = nodeName;
        this.localPort = localPort;
    }

    @Override
    public ChannelFuture connect(OutboundRequest request) {
        final Socks5ProxyHandler proxyHandler =
                new Socks5ProxyHandler(new InetSocketAddress(LOCAL_HOST, localPort));
        proxyHandler.setConnectTimeoutMillis(PROXY_HANDSHAKE_TIMEOUT_MILLIS);
        Bootstrap bootstrap = OutboundSupport.bootstrap(request, new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(SocketChannel ch) {
                //协议 handler 在前：负责与本地 sing-box SOCKS5 入站握手，完成后移除内部编解码器
                ch.pipeline().addLast(proxyHandler);
                OutboundSupport.addTail(ch.pipeline(), request);
            }
        }).resolver(NoopAddressResolverGroup.INSTANCE);
        //未解析地址目标：保证目标域名以 DOMAIN 形式交给 sing-box，而不是本地解析成 IP
        ChannelFuture tcpFuture = bootstrap.connect(
                InetSocketAddress.createUnresolved(request.getTargetHost(), request.getTargetPort()));
        final Channel outboundChannel = tcpFuture.channel();
        if (outboundChannel == null) {
            //Channel 创建失败等极端场景：直接返回 TCP future
            return tcpFuture;
        }
        //返回属于出站 channel 的 promise，仅在本地 TCP 连接与 SOCKS5 握手全部成功后才成功；
        //Netty Socks5ProxyHandler 的 connect promise 只表示 TCP 连接完成，握手异步通过 handler.connectFuture() 完成
        final ChannelPromise resultPromise = outboundChannel.newPromise();
        tcpFuture.addListener(new ChannelFutureListener() {
            @Override
            public void operationComplete(ChannelFuture future) {
                if (!future.isSuccess()) {
                    resultPromise.tryFailure(future.cause() != null
                            ? future.cause() : new IOException("连接本地 sing-box SOCKS5 端口失败"));
                    return;
                }
                Socks5ProxyHandler handler = outboundChannel.pipeline().get(Socks5ProxyHandler.class);
                if (handler == null) {
                    outboundChannel.close();
                    resultPromise.tryFailure(new IOException("出站 pipeline 缺少 Socks5ProxyHandler"));
                    return;
                }
                final Future<Channel> handshakeFuture = handler.connectFuture();
                if (handshakeFuture.isDone()) {
                    forwardHandshakeResult(resultPromise, handshakeFuture);
                } else {
                    handshakeFuture.addListener(new GenericFutureListener<Future<Channel>>() {
                        @Override
                        public void operationComplete(Future<Channel> handshake) {
                            forwardHandshakeResult(resultPromise, handshake);
                        }
                    });
                }
            }
        });
        return resultPromise;
    }

    private static void forwardHandshakeResult(ChannelPromise resultPromise, Future<Channel> handshakeFuture) {
        if (handshakeFuture.isSuccess()) {
            resultPromise.trySuccess();
            return;
        }
        Throwable cause = handshakeFuture.cause();
        resultPromise.tryFailure(cause != null ? cause
                : new IOException("SOCKS5 握手失败（sing-box 未返回具体原因）"));
    }

    @Override
    public String label() {
        return "sing-box " + nodeName + "(" + nodeId + ") -> " + LOCAL_HOST + ":" + localPort;
    }
}
