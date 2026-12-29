package com.kdyzm.trojan.client.netty.proxy;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

/**
 * 协议 codec 注册表：按 scheme 分发分享链接解析，按协议类型查找 codec。
 */
public final class ProxyCodecRegistry {

    private final Map<ProtocolType, ProtocolCodec> codecs;
    private final Map<String, ProtocolType> schemeTypes;

    public ProxyCodecRegistry() {
        Map<ProtocolType, ProtocolCodec> codecMap = new EnumMap<>(ProtocolType.class);
        codecMap.put(ProtocolType.VLESS, new VlessCodec());
        codecMap.put(ProtocolType.HYSTERIA2, new Hysteria2Codec());
        codecMap.put(ProtocolType.TROJAN, new TrojanCodec());
        this.codecs = Collections.unmodifiableMap(codecMap);

        Map<String, ProtocolType> schemes = new HashMap<>();
        schemes.put("vless", ProtocolType.VLESS);
        schemes.put("hysteria2", ProtocolType.HYSTERIA2);
        schemes.put("hy2", ProtocolType.HYSTERIA2);
        schemes.put("trojan", ProtocolType.TROJAN);
        this.schemeTypes = Collections.unmodifiableMap(schemes);
    }

    /**
     * 解析分享链接，scheme 大小写不敏感；不支持的协议抛出 IllegalArgumentException。
     */
    public ProxyNode parseLink(String link, String id) {
        String scheme = LinkSupport.extractScheme(link);
        ProtocolType type = schemeTypes.get(scheme);
        if (type == null) {
            throw new IllegalArgumentException("不支持的协议: " + scheme);
        }
        return codecs.get(type).parseLink(link, id);
    }

    /**
     * 按协议类型返回 codec。
     */
    public ProtocolCodec codec(ProtocolType type) {
        if (type == null) {
            throw new IllegalArgumentException("协议类型不能为空");
        }
        ProtocolCodec codec = codecs.get(type);
        if (codec == null) {
            throw new IllegalArgumentException("不支持的协议: " + type.wireName());
        }
        return codec;
    }
}
