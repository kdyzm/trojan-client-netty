package com.kdyzm.trojan.client.netty.outbound;

import com.kdyzm.trojan.client.netty.encoder.TrojanRequestEncoder;
import com.kdyzm.trojan.client.netty.properties.ConfigProperties;
import com.kdyzm.trojan.client.netty.util.IpUtil;
import com.kdyzm.trojan.client.netty.util.SslUtil;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.socket.SocketChannel;

/**
 * 原生 Trojan 出站：TLS 连接 config.yml 中配置的 trojan 服务端，
 * 首段业务数据由 TrojanRequestEncoder 包装为 trojan 握手帧，行为与原内联实现一致。
 */
public class NativeTrojanOutbound implements Outbound {

    private final ConfigProperties configProperties;

    public NativeTrojanOutbound(ConfigProperties configProperties) {
        this.configProperties = configProperties;
    }

    @Override
    public ChannelFuture connect(OutboundRequest request) {
        final String password = configProperties.getTrojanPassword();
        final int atyp = IpUtil.parseAddress(request.getTargetHost()).byteValue();
        final String targetHost = request.getTargetHost();
        final int targetPort = request.getTargetPort();
        Bootstrap bootstrap = OutboundSupport.bootstrap(request, new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(SocketChannel ch) {
                ch.pipeline().addLast(SslUtil.getContext().newHandler(ch.alloc()));
                ch.pipeline().addLast(new TrojanRequestEncoder(password, atyp, targetHost, targetPort));
                OutboundSupport.addTail(ch.pipeline(), request);
            }
        });
        return bootstrap.connect(configProperties.getTrojanServerHost(), configProperties.getTrojanServerPort());
    }

    @Override
    public String label() {
        return "native-trojan " + configProperties.getTrojanServerHost()
                + ":" + configProperties.getTrojanServerPort();
    }
}
