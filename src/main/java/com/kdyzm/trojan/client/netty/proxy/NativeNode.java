package com.kdyzm.trojan.client.netty.proxy;

import com.kdyzm.trojan.client.netty.properties.ConfigProperties;

/**
 * 原生 Trojan 节点：字段来自 config.yml，固定 id 为 native-trojan。
 * 仅用于内部展示与出站决策，不写入 nodes.yml，也不可通过节点管理接口编辑或删除。
 */
public final class NativeNode {

    /**
     * 原生 Trojan 节点固定 id
     */
    public static final String NATIVE_ID = "native-trojan";

    private NativeNode() {
    }

    /**
     * 由 config.yml 的 trojan.server.host/port 与 trojan.password 构造原生节点视图。
     */
    public static ProxyNode fromConfig(ConfigProperties properties) {
        if (properties == null) {
            throw new IllegalArgumentException("配置不能为空");
        }
        return ProxyNode.builder()
                .id(NATIVE_ID)
                .name("原生 Trojan")
                .protocol(ProtocolType.TROJAN)
                .server(properties.getTrojanServerHost())
                .port(properties.getTrojanServerPort())
                .source(NodeSource.NATIVE)
                .password(properties.getTrojanPassword())
                .allowInsecure(false)
                .build();
    }
}
