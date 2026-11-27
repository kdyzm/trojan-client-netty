package com.kdyzm.trojan.client.netty.inbound.http;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpResponseEncoder;

/**
 * 只编码“本地生成”的 HTTP 响应（错误页、CONNECT 200、黑名单页），
 * 源站返回的响应是已编码的 ByteBuf，原样透传。
 * 这样可以保留 HttpRequestDecoder 的请求体解析状态，避免中途替换编解码器丢失 POST 请求体。
 */
public class LocalResponseEncoder extends ChannelOutboundHandlerAdapter {

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        if (!(msg instanceof FullHttpResponse)) {
            ctx.write(msg, promise);
            return;
        }
        EmbeddedChannel encoder = new EmbeddedChannel(new HttpResponseEncoder());
        ByteBuf combined = ctx.alloc().buffer();
        try {
            //写入编码器后由编码器负责释放 msg
            encoder.writeOutbound(msg);
            Object encoded;
            while ((encoded = encoder.readOutbound()) != null) {
                ByteBuf buf = (ByteBuf) encoded;
                combined.writeBytes(buf, buf.readerIndex(), buf.readableBytes());
                buf.release();
            }
            encoder.finishAndReleaseAll();
            ctx.write(combined, promise);
        } catch (Throwable t) {
            combined.release();
            encoder.finishAndReleaseAll();
            promise.setFailure(t);
        }
    }
}
