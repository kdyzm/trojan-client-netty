package com.kdyzm.trojan.client.netty.inbound;

import com.kdyzm.trojan.client.netty.web.StaticResources;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.util.ReferenceCountUtil;
import lombok.extern.slf4j.Slf4j;

/**
 * 黑名单拦截提示页：返回 blacklist.html 内容后按 keep-alive 决定是否关闭。
 * 页面字节由 StaticResources 从 classpath 读取并缓存，随 jar 发布。
 *
 * @author kdyzm
 * @date 2021/4/26
 */
@Slf4j
public class BlackListInboundHandler extends ChannelInboundHandlerAdapter {

    private static final byte[] FALLBACK =
            "<html><body><h1>Access Denied</h1></body></html>".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    /** 触发拦截的协议：http / connect / socks5，用于统一日志前缀 */
    private final String protocol;
    private final String targetHost;
    private final int targetPort;
    private boolean blockLogged;

    public BlackListInboundHandler() {
        this("http", null, -1);
    }

    public BlackListInboundHandler(String protocol, String targetHost, int targetPort) {
        this.protocol = protocol;
        this.targetHost = targetHost;
        this.targetPort = targetPort;
    }

    private static byte[] loadHtml() {
        return StaticResources.load("/blacklist.html", FALLBACK);
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (!(msg instanceof HttpRequest)) {
            log.info("非 http 请求，直接关闭channel");
            //socks5 腿上的 TLS/原始字节等：先释放再关闭，避免引用泄漏
            ReferenceCountUtil.release(msg);
            ctx.channel().close();
            return;
        }
        HttpRequest request = (HttpRequest) msg;
        if (!blockLogged) {
            blockLogged = true;
            if (targetHost != null && !targetHost.isEmpty()) {
                log.info("[block][{}] {}:{}", protocol, targetHost, targetPort);
            } else {
                log.info("[block][{}] {}", protocol, request.uri());
            }
        }
        if ("/favicon.ico".equalsIgnoreCase(request.uri())) {
            log.info("不处理 /favicon.ico 请求");
            ctx.channel().close();
            return;
        }
        byte[] html = loadHtml();
        // HEAD 只返回头，不能带 body，否则 keep-alive 连接上后续响应会被客户端误解析
        boolean head = io.netty.handler.codec.http.HttpMethod.HEAD.equals(request.method());
        ByteBuf content = head ? Unpooled.EMPTY_BUFFER : Unpooled.wrappedBuffer(html);
        FullHttpResponse response = new DefaultFullHttpResponse(request.protocolVersion(),
                HttpResponseStatus.OK, content);
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, "text/html; charset=UTF-8");
        response.headers().setInt(HttpHeaderNames.CONTENT_LENGTH, html.length);
        boolean keepAlive = HttpUtil.isKeepAlive(request);
        if (keepAlive) {
            response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.KEEP_ALIVE);
        }
        ChannelFuture future = ctx.writeAndFlush(response);
        if (!keepAlive) {
            future.addListener(ChannelFutureListener.CLOSE);
        }
    }
}
