package com.kdyzm.trojan.client.netty.singbox;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * 本地端口可连接性探测抽象；默认实现以 300ms 超时尝试连接 127.0.0.1:port。
 */
@FunctionalInterface
public interface PortProbe {

    boolean isOpen(int port);

    /** 默认实现：TCP 连接 127.0.0.1:port，300ms 超时 */
    static PortProbe defaultProbe() {
        return port -> {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 300);
                return true;
            } catch (IOException e) {
                return false;
            }
        };
    }
}
