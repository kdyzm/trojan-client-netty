package com.kdyzm.trojan.client.netty.inbound.http;

import com.kdyzm.trojan.client.netty.encoder.TrojanRequestEncoder;
import com.kdyzm.trojan.client.netty.inbound.BlackListInboundHandler;
import com.kdyzm.trojan.client.netty.inbound.RelayHandler;
import com.kdyzm.trojan.client.netty.models.HostPort;
import com.kdyzm.trojan.client.netty.monitor.ConnectionTrafficHandler;
import com.kdyzm.trojan.client.netty.monitor.TrafficCounter;
import com.kdyzm.trojan.client.netty.routing.RoutingDecision;
import com.kdyzm.trojan.client.netty.routing.RuleEngine;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.util.IpUtil;
import com.kdyzm.trojan.client.netty.util.SslUtil;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.http.*;
import io.netty.util.CharsetUtil;
import io.netty.util.ReferenceCountUtil;
import lombok.extern.slf4j.Slf4j;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * HTTP/HTTPS 本地代理。
 * CONNECT 请求：决策后建立隧道，随后双向原始字节透传。
 * 明文 HTTP：保持 HTTP 编解码器，逐请求解析目标、改写为 origin-form 后再转发；
 * 同一连接目标/路由不变时复用出站连接，变化时透明切换；Upgrade 请求转发后切回原始透传。
 * pipeline 的增删与状态变更全部在客户端 eventLoop 上串行执行。
 *
 * @author kdyzm
 * @date 2021/5/14
 */
@Slf4j
public class HttpProxyInboundHandler extends SimpleChannelInboundHandler<HttpObject> {

    /**
     * 出站连接超时时间
     */
    private static final int CONNECT_TIMEOUT_MILLIS = 2000;

    private final RuleEngine ruleEngine;

    private final ConfigProperties configProperties;

    private final EventLoopGroup eventExecutors;

    private final RelayHandler relayHandler;

    /** 首个 HttpRequest 是否已消费 */
    private final AtomicBoolean decided = new AtomicBoolean(false);

    /** 当前请求编码后的字节：连接/切换期间暂存，连接就绪后写出 */
    private ByteBuf pending;

    /** 当前请求的编码器（HttpRequest 头部之后继续编码 HttpContent） */
    private EmbeddedChannel requestEncoderChannel;

    /** 明文 HTTP 转发模式下的出站连接 */
    private Channel httpOutbound;

    private String httpHost;

    private int httpPort;

    private RoutingDecision httpDecision;

    /** 是否已进入逐请求 HTTP 转发模式（区别于 CONNECT 隧道） */
    private boolean httpMode;

    public HttpProxyInboundHandler(RuleEngine ruleEngine, ConfigProperties configProperties,
                                   EventLoopGroup eventExecutors, RelayHandler relayHandler) {
        this.ruleEngine = ruleEngine;
        this.configProperties = configProperties;
        this.eventExecutors = eventExecutors;
        this.relayHandler = relayHandler;
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) {
        ctx.flush();
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, HttpObject msg) throws Exception {
        if (msg.decoderResult().isFailure()) {
            //畸形请求不能继续转发，否则会形成 framing 歧义（请求走私形状）且解码器已进入 BAD_MESSAGE
            Throwable cause = msg.decoderResult().cause();
            log.warn("HTTP 消息解码失败，关闭连接: {}", cause == null ? "unknown" : cause.getMessage());
            HttpVersion version = msg instanceof HttpMessage
                    ? ((HttpMessage) msg).protocolVersion() : HttpVersion.HTTP_1_1;
            writeErrorAndClose(ctx, version, HttpResponseStatus.BAD_REQUEST);
            return;
        }
        if (msg instanceof HttpRequest) {
            HttpRequest request = (HttpRequest) msg;
            if (decided.compareAndSet(false, true)) {
                handleFirstRequest(ctx, request);
            } else {
                handleNextRequest(ctx, request);
            }
            return;
        }
        if (msg instanceof HttpContent) {
            //当前请求仍处于连接/转发状态：继续编码并按需写出
            encodeAndWrite((HttpContent) msg);
        }
    }

    private void handleFirstRequest(ChannelHandlerContext ctx, HttpRequest req) {
        HttpMethod method = req.method();
        HostPort target = resolveTarget(method, req.uri(), req.headers().get("Host"));
        if (target.getHost().isEmpty()) {
            log.warn("无法从请求中解析目标，已返回 400: method={}, uri={}",
                    method, brief(req.uri()));
            writeErrorAndClose(ctx, req.protocolVersion(), HttpResponseStatus.BAD_REQUEST);
            return;
        }
        final String host = target.getHost();
        int parsedPort = target.getPort();
        final int port;
        final boolean upgrade;
        if (method.equals(HttpMethod.CONNECT)) {
            port = parsedPort == -1 ? 443 : parsedPort;
            pending = null;
            upgrade = false;
        } else {
            port = parsedPort == -1 ? 80 : parsedPort;
            normalizeForOriginServer(req);
            upgrade = isUpgradeRequest(req);
            requestEncoderChannel = new EmbeddedChannel(new HttpRequestEncoder());
            pending = Unpooled.buffer();
            encodeAndWrite(req);
        }
        final HttpVersion version = req.protocolVersion();
        // HttpRequest 接口本身不是 ReferenceCounted（仅 FullHttpRequest 是），用 ReferenceCountUtil 兜底
        ReferenceCountUtil.retain(req);
        ruleEngine.decide(host, port).whenComplete((decision, error) ->
                ctx.executor().execute(() -> {
                    if (error != null) {
                        ReferenceCountUtil.release(req);
                        onConnectFailure(ctx, host, port);
                        return;
                    }
                    handleDecision(ctx, req, method, version, host, port, decision, upgrade);
                }));
    }

    private void handleDecision(ChannelHandlerContext ctx, HttpRequest req, HttpMethod method,
                                HttpVersion version, String host, int port, RoutingDecision decision,
                                boolean upgrade) {
        if (!ctx.channel().isActive()) {
            ReferenceCountUtil.release(req);
            releasePending();
            return;
        }
        if (decision == RoutingDecision.BLOCK) {
            releasePending();
            ctx.pipeline().remove(RelayHandler.class);
            ctx.pipeline().addLast(new BlackListInboundHandler(
                    HttpMethod.CONNECT.equals(method) ? "connect" : "http", host, port));
            ctx.pipeline().remove(HttpProxyInboundHandler.class);
            ctx.pipeline().fireChannelRead(req);
            updateCounter(ctx, RoutingDecision.BLOCK, host, port);
            return;
        }
        ReferenceCountUtil.release(req);
        if (method.equals(HttpMethod.CONNECT)) {
            if (decision == RoutingDecision.PROXY) {
                proxyConnectTunnel(decision, ctx, host, port, version);
            } else {
                directConnectTunnel(decision, ctx, host, port, version);
            }
        } else {
            connectHttp(decision, ctx, host, port, upgrade);
        }
    }

    /**
     * 同一客户端连接上的后续明文 HTTP 请求：重新解析目标与路由规则后转发。
     * 目标/路由不变时复用出站连接；变化时透明切换（关闭旧连接、建立新连接）。
     */
    private void handleNextRequest(ChannelHandlerContext ctx, HttpRequest req) {
        if (!httpMode || httpOutbound == null) {
            log.warn("首个请求尚未建立转发连接，忽略同连接后续请求");
            ctx.close();
            return;
        }
        if (HttpMethod.CONNECT.equals(req.method())) {
            handleNextConnect(ctx, req);
            return;
        }
        //不支持 pipelining：上一个请求尚未转发完成时又来新请求，继续处理会把两个请求的字节发错目标
        if (pending != null || requestEncoderChannel != null) {
            log.warn("检测到 HTTP pipelining，当前实现不支持，关闭连接");
            ctx.close();
            return;
        }
        //防止上一请求异常残留下未关闭的编码器
        closeRequestEncoder();
        if (pending != null) {
            pending.release();
            pending = null;
        }
        HostPort target = resolveTarget(req.method(), req.uri(), req.headers().get("Host"));
        if (target.getHost().isEmpty()) {
            log.warn("无法从后续请求中解析目标，已返回 400: method={}, uri={}",
                    req.method(), brief(req.uri()));
            writeErrorAndClose(ctx, req.protocolVersion(), HttpResponseStatus.BAD_REQUEST);
            return;
        }
        final String host = target.getHost();
        final int port = target.getPort() == -1 ? 80 : target.getPort();
        final HttpVersion version = req.protocolVersion();
        final boolean upgrade = isUpgradeRequest(req);
        normalizeForOriginServer(req);
        requestEncoderChannel = new EmbeddedChannel(new HttpRequestEncoder());
        pending = Unpooled.buffer();
        encodeAndWrite(req);
        ReferenceCountUtil.retain(req);
        ruleEngine.decide(host, port).whenComplete((decision, error) ->
                ctx.executor().execute(() -> {
                    if (error != null) {
                        ReferenceCountUtil.release(req);
                        releasePending();
                        onConnectFailure(ctx, host, port);
                        return;
                    }
                    handleNextDecision(ctx, req, version, host, port, decision, upgrade);
                }));
    }

    private void handleNextDecision(ChannelHandlerContext ctx, HttpRequest req, HttpVersion version,
                                    String host, int port, RoutingDecision decision, boolean upgrade) {
        if (!ctx.channel().isActive()) {
            ReferenceCountUtil.release(req);
            releasePending();
            return;
        }
        if (decision == RoutingDecision.BLOCK) {
            ReferenceCountUtil.release(req);
            releasePending();
            writeErrorAndClose(ctx, version, HttpResponseStatus.FORBIDDEN);
            updateCounter(ctx, RoutingDecision.BLOCK, host, port);
            return;
        }
        ReferenceCountUtil.release(req);
        boolean reuse = httpOutbound != null && httpOutbound.isActive()
                && host.equals(httpHost) && port == httpPort && decision == httpDecision;
        if (reuse) {
            if (upgrade) {
                installUpgradeWatcher(httpOutbound, ctx);
            }
            flushPending();
            updateCounter(ctx, decision, host, port);
        } else {
            connectHttp(decision, ctx, host, port, upgrade);
        }
    }

    /**
     * 已建立的 keep-alive 代理连接上再次收到 CONNECT：关闭旧出站连接后按隧道流程处理。
     */
    private void handleNextConnect(ChannelHandlerContext ctx, HttpRequest req) {
        closeRequestEncoder();
        releasePending();
        HostPort target = resolveTarget(HttpMethod.CONNECT, req.uri(), req.headers().get("Host"));
        if (target.getHost().isEmpty()) {
            writeErrorAndClose(ctx, req.protocolVersion(), HttpResponseStatus.BAD_REQUEST);
            return;
        }
        final String host = target.getHost();
        final int port = target.getPort() == -1 ? 443 : target.getPort();
        final HttpVersion version = req.protocolVersion();
        closeCurrentOutbound();
        ReferenceCountUtil.retain(req);
        ruleEngine.decide(host, port).whenComplete((decision, error) ->
                ctx.executor().execute(() -> {
                    ReferenceCountUtil.release(req);
                    if (!ctx.channel().isActive()) {
                        return;
                    }
                    if (error != null) {
                        onConnectFailure(ctx, host, port);
                        return;
                    }
                    if (decision == RoutingDecision.BLOCK) {
                        writeErrorAndClose(ctx, version, HttpResponseStatus.FORBIDDEN);
                        return;
                    }
                    if (decision == RoutingDecision.PROXY) {
                        proxyConnectTunnel(decision, ctx, host, port, version);
                    } else {
                        directConnectTunnel(decision, ctx, host, port, version);
                    }
                }));
    }

    private void encodeAndWrite(HttpObject obj) {
        if (requestEncoderChannel == null) {
            return;
        }
        // HttpRequestEncoder 编码完成后会释放入参；先 retain 抵消其消耗。
        requestEncoderChannel.writeOutbound(ReferenceCountUtil.retain(obj));
        Object encoded;
        while ((encoded = requestEncoderChannel.readOutbound()) != null) {
            ByteBuf buf = (ByteBuf) encoded;
            if (pending != null) {
                pending.writeBytes(buf, buf.readerIndex(), buf.readableBytes());
                buf.release();
            } else if (httpOutbound != null && httpOutbound.isActive()) {
                httpOutbound.writeAndFlush(buf);
            } else {
                buf.release();
            }
        }
        if (obj instanceof LastHttpContent) {
            closeRequestEncoder();
        }
    }

    private void flushPending() {
        if (pending == null) {
            return;
        }
        ByteBuf data = pending;
        pending = null;
        if (httpOutbound != null && httpOutbound.isActive()) {
            httpOutbound.writeAndFlush(data);
        } else {
            data.release();
        }
    }

    private void releasePending() {
        if (pending != null) {
            pending.release();
            pending = null;
        }
        closeRequestEncoder();
    }

    private void closeRequestEncoder() {
        if (requestEncoderChannel != null) {
            requestEncoderChannel.finishAndReleaseAll();
            requestEncoderChannel = null;
        }
    }

    private void connectHttp(RoutingDecision decision, ChannelHandlerContext ctx, String host, int port,
                             boolean upgrade) {
        //切换目标时先关闭旧连接并禁止其级联关闭客户端，避免旧连接在等待新连接期间断开把客户端带走
        closeCurrentOutbound();
        final ChannelFuture future;
        if (decision == RoutingDecision.PROXY) {
            log.info("[proxy][http] {}:{}", host, port);
            int atyp = IpUtil.parseAddress(host).byteValue();
            future = connectOutbound(configProperties.getTrojanServerHost(),
                    configProperties.getTrojanServerPort(), new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) throws Exception {
                            ch.pipeline().addLast(SslUtil.getContext().newHandler(ch.alloc()));
                            ch.pipeline().addLast(new TrojanRequestEncoder(
                                    configProperties.getTrojanPassword(), atyp, host, port));
                            ch.pipeline().addLast(new UpgradeResponseWatcher(ctx));
                            ch.pipeline().addLast(new RelayHandler(ctx.channel()));
                        }
                    });
        } else {
            log.info("[direct][http] {}:{}", host, port);
            future = connectOutbound(host, port, new ChannelInitializer<SocketChannel>() {
                @Override
                protected void initChannel(SocketChannel ch) throws Exception {
                    ch.pipeline().addLast(new UpgradeResponseWatcher(ctx));
                    ch.pipeline().addLast(new RelayHandler(ctx.channel()));
                }
            });
        }
        future.addListener((ChannelFuture f) -> {
            Channel clientChannel = ctx.channel();
            if (f.isSuccess()) {
                clientChannel.eventLoop().execute(() ->
                        onHttpConnected(ctx, f.channel(), decision, host, port, upgrade));
            } else if (decision == RoutingDecision.PROXY) {
                clientChannel.eventLoop().execute(() -> onConnectFailure(ctx,
                        configProperties.getTrojanServerHost(), configProperties.getTrojanServerPort()));
            } else {
                clientChannel.eventLoop().execute(() -> onConnectFailure(ctx, host, port));
            }
        });
    }

    /**
     * 明文 HTTP 出站连接建立成功：写出暂存请求；若是切换目标则先关闭旧连接（不级联关闭客户端）。
     */
    private void onHttpConnected(ChannelHandlerContext ctx, Channel outboundChannel,
                                 RoutingDecision decision, String host, int port, boolean upgrade) {
        if (!ctx.channel().isActive()) {
            releasePending();
            outboundChannel.close();
            return;
        }
        Channel old = httpOutbound;
        if (old != null && old != outboundChannel) {
            RelayHandler oldRelay = old.pipeline().get(RelayHandler.class);
            if (oldRelay != null) {
                oldRelay.disableCascadeClose();
            }
            old.close();
        }
        httpOutbound = outboundChannel;
        httpHost = host;
        httpPort = port;
        httpDecision = decision;
        httpMode = true;
        flushPending();
        updateCounter(ctx, decision, host, port);
        //Upgrade 不在这里直接切原始透传：只有源站真正返回 101 时 watcher 才切换，
        //否则源站拒绝 Upgrade（200/4xx）后连接仍应保持 HTTP 代理语义
    }

    /** 主动关闭当前 HTTP 出站连接；先关闭级联，避免旧连接断开时关闭客户端 */
    private void closeCurrentOutbound() {
        Channel old = httpOutbound;
        httpOutbound = null;
        if (old != null) {
            RelayHandler oldRelay = old.pipeline().get(RelayHandler.class);
            if (oldRelay != null) {
                oldRelay.disableCascadeClose();
            }
            old.close();
        }
    }

    /**
     * Upgrade/WebSocket：请求已转发，后续双向字节切换为原始透传。
     */
    private void enterRawTunnel(ChannelHandlerContext ctx) {
        flushPending();
        closeRequestEncoder();
        if (!ctx.channel().isActive()) {
            if (httpOutbound != null) {
                httpOutbound.close();
            }
            return;
        }
        if (httpOutbound == null) {
            ctx.close();
            return;
        }
        ChannelPipeline p = ctx.pipeline();
        //先激活 relay 再移除 decoder：decoder 的 handlerRemoved 会把它缓存的尾部字节向后触发，
        //此时 relay 已就绪，早到的 WebSocket/TLS 字节不会丢给未激活 relay
        relayHandler.activate(httpOutbound);
        if (p.get(HttpProxyInboundHandler.class) != null) {
            p.remove(HttpProxyInboundHandler.class);
        }
        if (p.get(HttpRequestDecoder.class) != null) {
            p.remove(HttpRequestDecoder.class);
        }
        if (p.get(LocalResponseEncoder.class) != null) {
            p.remove(LocalResponseEncoder.class);
        }
    }

    /** 为已有出站连接安装 Upgrade 响应观察器（同一连接上再次发起 Upgrade 时） */
    private void installUpgradeWatcher(Channel outbound, ChannelHandlerContext clientCtx) {
        if (outbound == null || !outbound.isActive()
                || outbound.pipeline().get(UpgradeResponseWatcher.class) != null) {
            return;
        }
        ChannelHandlerContext relayCtx = outbound.pipeline().context(RelayHandler.class);
        if (relayCtx == null) {
            return;
        }
        outbound.pipeline().addBefore(relayCtx.name(), "upgradeWatcher",
                new UpgradeResponseWatcher(clientCtx));
    }

    /**
     * 观察出站响应的首个响应头：只有 101 Switching Protocols 才把客户端切到原始透传；
     * 源站拒绝 Upgrade（例如 200/403）时保持 HTTP 转发模式，避免后续请求绕过规则。
     * 100 Continue 等 1xx（非 101）继续等待下一个响应。
     */
    private final class UpgradeResponseWatcher extends ChannelInboundHandlerAdapter {
        private final ChannelHandlerContext clientCtx;
        private final StringBuilder header = new StringBuilder();
        private boolean decided;

        private UpgradeResponseWatcher(ChannelHandlerContext clientCtx) {
            this.clientCtx = clientCtx;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (!decided && msg instanceof ByteBuf) {
                ByteBuf buf = (ByteBuf) msg;
                if (header.length() < 8192
                        && buf.readableBytes() > 0) {
                    header.append(buf.toString(buf.readerIndex(), buf.readableBytes(), CharsetUtil.US_ASCII));
                }
                int end = header.indexOf("\r\n\r\n");
                if (end >= 0) {
                    String head = header.substring(0, end);
                    if (head.startsWith("HTTP/1.1 100") || head.startsWith("HTTP/1.0 100")) {
                        //100 Continue 是过渡响应，继续等待真正的响应
                        header.setLength(0);
                    } else {
                        decided = true;
                        boolean upgrade = head.startsWith("HTTP/1.1 101") || head.startsWith("HTTP/1.0 101");
                        ctx.pipeline().remove(this);
                        if (upgrade) {
                            clientCtx.executor().execute(() -> enterRawTunnel(clientCtx));
                        }
                    }
                }
            }
            ctx.fireChannelRead(msg);
        }
    }

    private void updateCounter(ChannelHandlerContext ctx, RoutingDecision decision, String host, int port) {
        TrafficCounter counter = ctx.channel().attr(ConnectionTrafficHandler.COUNTER_KEY).get();
        if (counter != null) {
            counter.setTarget("http", decision, host, port);
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        releasePending();
        Channel out = httpOutbound;
        httpOutbound = null;
        httpMode = false;
        if (out != null) {
            RelayHandler outRelay = out.pipeline().get(RelayHandler.class);
            if (outRelay != null) {
                outRelay.disableCascadeClose();
            }
            out.close();
        }
        ctx.fireChannelInactive();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
        log.warn("HTTP 代理连接异常: {}", cause.getMessage());
        releasePending();
        if (httpOutbound != null) {
            httpOutbound.close();
        }
        ctx.close();
    }

    /**
     * 连接建立成功后的 CONNECT 隧道收尾：移除 HTTP 编解码器并激活双向透传。
     */
    private void activateRelay(ChannelHandlerContext ctx, Channel outboundChannel,
                               RoutingDecision decision, String host, int port) {
        if (!ctx.channel().isActive()) {
            releasePending();
            outboundChannel.close();
            return;
        }
        ChannelPipeline p = ctx.pipeline();
        //先激活 relay，再移除 decoder，让 decoder 缓存中的早期 TLS 字节仍能到达出站连接
        relayHandler.activate(outboundChannel);
        if (p.get(HttpProxyInboundHandler.class) != null) {
            p.remove(HttpProxyInboundHandler.class);
        }
        if (p.get(HttpRequestDecoder.class) != null) {
            p.remove(HttpRequestDecoder.class);
        }
        if (p.get(LocalResponseEncoder.class) != null) {
            p.remove(LocalResponseEncoder.class);
        }
        updateCounter(ctx, decision, host, port);
        closeRequestEncoder();
    }

    /**
     * 连接失败统一处理（执行于客户端 eventLoop）：回 502、释放暂存并关闭连接
     */
    private void onConnectFailure(ChannelHandlerContext ctx, String target, int port) {
        log.error("连接目标服务器失败,host={},port={}", target, port);
        releasePending();
        writeErrorAndClose(ctx, HttpVersion.HTTP_1_1, HttpResponseStatus.BAD_GATEWAY);
    }

    /**
     * 写错误响应并关闭连接。HTTP 端口始终有 LocalResponseEncoder，可直接写 FullHttpResponse。
     */
    private void writeErrorAndClose(ChannelHandlerContext ctx, HttpVersion version, HttpResponseStatus status) {
        DefaultFullHttpResponse resp = new DefaultFullHttpResponse(version, status);
        resp.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0);
        ctx.writeAndFlush(resp).addListener(ChannelFutureListener.CLOSE);
    }

    /** 发起出站连接（普通 http 与 CONNECT 共用装配差异由调用方决定） */
    private ChannelFuture connectOutbound(String remoteHost, int remotePort, ChannelInitializer<SocketChannel> initializer) {
        Bootstrap bootstrap = new Bootstrap();
        return bootstrap.group(eventExecutors)
                .channel(NioSocketChannel.class)
                .remoteAddress(remoteHost, remotePort)
                .handler(initializer)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MILLIS)
                .connect();
    }

    private void proxyConnectTunnel(RoutingDecision decision, ChannelHandlerContext ctx, String host, int port,
                                    HttpVersion version) {
        log.info("[proxy][connect] {}:{}", host, port);
        int atyp = IpUtil.parseAddress(host).byteValue();
        ChannelFuture future = connectOutbound(configProperties.getTrojanServerHost(),
                configProperties.getTrojanServerPort(), new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) throws Exception {
                        ch.pipeline().addLast(SslUtil.getContext().newHandler(ch.alloc()));
                        ch.pipeline().addLast(new TrojanRequestEncoder(
                                configProperties.getTrojanPassword(), atyp, host, port));
                        ch.pipeline().addLast(new RelayHandler(ctx.channel()));
                    }
                });
        future.addListener((ChannelFuture f) -> {
            Channel clientChannel = ctx.channel();
            if (f.isSuccess()) {
                clientChannel.eventLoop().execute(() -> {
                    //先回 200（浏览器收到后才发送 TLS 数据），随后切换透传
                    DefaultFullHttpResponse ok = new DefaultFullHttpResponse(version, new HttpResponseStatus(200, "OK"));
                    ctx.writeAndFlush(ok).addListener((ChannelFuture done) ->
                            clientChannel.eventLoop().execute(() -> activateRelay(ctx, f.channel(), decision, host, port)));
                });
            } else {
                clientChannel.eventLoop().execute(() -> onConnectFailure(ctx,
                        configProperties.getTrojanServerHost(), configProperties.getTrojanServerPort()));
            }
        });
    }

    private void directConnectTunnel(RoutingDecision decision, ChannelHandlerContext ctx, String host, int port,
                                     HttpVersion version) {
        log.info("[direct][connect] {}:{}", host, port);
        ChannelFuture future = connectOutbound(host, port, new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(SocketChannel ch) throws Exception {
                ch.pipeline().addLast(new RelayHandler(ctx.channel()));
            }
        });
        future.addListener((ChannelFuture f) -> {
            Channel clientChannel = ctx.channel();
            if (f.isSuccess()) {
                clientChannel.eventLoop().execute(() -> {
                    DefaultFullHttpResponse ok = new DefaultFullHttpResponse(version, new HttpResponseStatus(200, "OK"));
                    ctx.writeAndFlush(ok).addListener((ChannelFuture done) ->
                            clientChannel.eventLoop().execute(() -> activateRelay(ctx, f.channel(), decision, host, port)));
                });
            } else {
                clientChannel.eventLoop().execute(() -> onConnectFailure(ctx, host, port));
            }
        });
    }

    /**
     * 构造 502 Bad Gateway 响应：代理无法连接上游时返回给浏览器，替代直接断开
     */
    static FullHttpResponse badGatewayResponse(HttpVersion version) {
        DefaultFullHttpResponse resp = new DefaultFullHttpResponse(version, HttpResponseStatus.BAD_GATEWAY);
        resp.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0);
        return resp;
    }

    /**
     * 构造 400 Bad Request 响应：请求行与 Host 都无法给出目标时使用
     */
    static FullHttpResponse badRequestResponse(HttpVersion version) {
        DefaultFullHttpResponse resp = new DefaultFullHttpResponse(version, HttpResponseStatus.BAD_REQUEST);
        resp.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0);
        return resp;
    }

    /**
     * 构造 403 Forbidden 响应：后续请求命中 BLOCK 规则时使用（首请求仍返回黑名单提示页）
     */
    static FullHttpResponse forbiddenResponse(HttpVersion version) {
        DefaultFullHttpResponse resp = new DefaultFullHttpResponse(version, HttpResponseStatus.FORBIDDEN);
        resp.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0);
        return resp;
    }

    /**
     * 转发给源站前把 absolute-form 请求行改写为 origin-form（RFC 7230 §5.3.2），
     * 并剔除代理专用逐跳头（RFC 7230 §6.1）。CONNECT 不经过本方法。
     */
    static void normalizeForOriginServer(HttpRequest req) {
        String uri = req.uri();
        if (uri != null) {
            try {
                java.net.URI parsed = new java.net.URI(uri);
                String scheme = parsed.getScheme();
                if (scheme != null && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
                    String path = parsed.getRawPath();
                    if (path == null || path.isEmpty()) {
                        path = "/";
                    }
                    String query = parsed.getRawQuery();
                    if (query != null) {
                        path = path + "?" + query;
                    }
                    req.setUri(path);
                    //absolute-form 的 authority 是唯一可信目标：同步 Host，避免 origin 按另一个 vhost 处理
                    String authority = parsed.getRawAuthority();
                    if (authority != null && !authority.isEmpty()) {
                        int at = authority.lastIndexOf('@');
                        if (at >= 0) {
                            authority = authority.substring(at + 1);
                        }
                        if (!authority.isEmpty()) {
                            req.headers().set(HttpHeaderNames.HOST, authority);
                        }
                    }
                }
            } catch (java.net.URISyntaxException ignored) {
                //非法 URI 保持原样，交由源站判定
            }
        }
        req.headers().remove("Proxy-Connection");
        req.headers().remove(HttpHeaderNames.PROXY_AUTHORIZATION);
    }

    /** Upgrade/WebSocket 请求：转发后需要切回原始透传 */
    static boolean isUpgradeRequest(HttpRequest req) {
        String upgrade = req.headers().get(HttpHeaderNames.UPGRADE);
        if (upgrade != null && !upgrade.trim().isEmpty()) {
            return true;
        }
        String connection = req.headers().get(HttpHeaderNames.CONNECTION);
        return connection != null && connection.toLowerCase(Locale.ROOT).contains("upgrade");
    }

    /**
     * 解析请求目标：优先请求行（CONNECT 的 authority-form 或普通请求的 absolute-form），
     * Host 头仅作回退。代理按 RFC 7230 应以 absolute-form 请求行为准。
     *
     * @param method     请求方法
     * @param uri        请求行中的 request-target
     * @param hostHeader Host 头原始值（可为 null）
     * @return host 为空表示无法确定目标，由调用方返回 400
     */
    static HostPort resolveTarget(HttpMethod method, String uri, String hostHeader) {
        if (HttpMethod.CONNECT.equals(method)) {
            HostPort absolute = parseAbsoluteForm(uri);
            if (absolute != null) {
                return absolute;
            }
            HostPort authority = parseHostHeader(uri);
            if (!authority.getHost().isEmpty()) {
                return authority;
            }
            return parseHostHeader(hostHeader);
        }
        HostPort absolute = parseAbsoluteForm(uri);
        return absolute != null ? absolute : parseHostHeader(hostHeader);
    }

    /** 解析 absolute-form 请求行（http://host[:port]/path）；非 absolute-form 返回 null */
    private static HostPort parseAbsoluteForm(String uri) {
        if (uri == null || uri.isEmpty()) {
            return null;
        }
        try {
            java.net.URI parsed = new java.net.URI(uri);
            String authority = parsed.getRawAuthority();
            if (authority == null || authority.isEmpty()) {
                return null;
            }
            int at = authority.lastIndexOf('@');
            if (at >= 0) {
                authority = authority.substring(at + 1);
            }
            HostPort hostPort = parseHostHeader(authority);
            return hostPort.getHost().isEmpty() ? null : hostPort;
        } catch (java.net.URISyntaxException e) {
            return null;
        }
    }

    private static String brief(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 200 ? value : value.substring(0, 200) + "…";
    }

    /**
     * 解析 Host 头为 host 与端口。
     * 支持 IPv6 字面量 [::1]:443 形式（修复 split(":") 解析错乱）；
     * port 缺失或非法时返回 -1，由调用方按协议默认（CONNECT→443，其余→80）。
     *
     * @param header Host 头原始值（可为 null）
     */
    static HostPort parseHostHeader(String header) {
        if (header == null) {
            return new HostPort("", -1);
        }
        String trimmed = header.trim();
        if (trimmed.isEmpty()) {
            return new HostPort("", -1);
        }
        if (trimmed.startsWith("[")) {
            //IPv6 字面量：host 在 [] 内，其后可选 :port
            int closeBracket = trimmed.indexOf(']');
            if (closeBracket < 0) {
                return new HostPort("", -1);
            }
            String host = trimmed.substring(1, closeBracket);
            String rest = trimmed.substring(closeBracket + 1);
            int port = rest.startsWith(":") ? parsePort(rest.substring(1)) : -1;
            return new HostPort(host, port);
        }
        int colon = trimmed.lastIndexOf(':');
        if (colon < 0) {
            return new HostPort(trimmed, -1);
        }
        return new HostPort(trimmed.substring(0, colon), parsePort(trimmed.substring(colon + 1)));
    }

    private static int parsePort(String portStr) {
        try {
            int port = Integer.parseInt(portStr);
            return port > 0 && port <= 65535 ? port : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
