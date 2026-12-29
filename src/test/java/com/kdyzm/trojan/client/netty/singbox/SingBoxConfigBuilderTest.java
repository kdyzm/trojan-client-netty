package com.kdyzm.trojan.client.netty.singbox;

import com.kdyzm.trojan.client.netty.proxy.NodeSource;
import com.kdyzm.trojan.client.netty.proxy.ProtocolType;
import com.kdyzm.trojan.client.netty.proxy.ProxyNode;
import org.junit.Test;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * SingBoxConfigBuilder 单元测试：验证各协议出站字段映射、JSON 转义与非法节点拒绝。
 */
public class SingBoxConfigBuilderTest {

    private final SingBoxConfigBuilder builder = new SingBoxConfigBuilder();

    @Test
    public void testBuildVlessRealityConfig() {
        String publicKey = repeat('A', 43);
        ProxyNode node = ProxyNode.builder()
                .id("node-1")
                .name("reality-node")
                .protocol(ProtocolType.VLESS)
                .server("example.com")
                .port(443)
                .source(NodeSource.MANUAL)
                .uuid("11111111-2222-3333-4444-555555555555")
                .flow("xtls-rprx-vision")
                .transport("tcp")
                .security("reality")
                .sni("www.example.com")
                .fingerprint("chrome")
                .publicKey(publicKey)
                .shortId("abcd1234")
                .build();

        Map<String, Object> config = parse(builder.build(node, 12345));

        Map<String, Object> log = map(config.get("log"));
        assertEquals("warn", log.get("level"));

        List<Object> inbounds = list(config.get("inbounds"));
        assertEquals(1, inbounds.size());
        Map<String, Object> inbound = map(inbounds.get(0));
        assertEquals("socks", inbound.get("type"));
        assertEquals("local-socks", inbound.get("tag"));
        assertEquals("127.0.0.1", inbound.get("listen"));
        assertEquals(12345, number(inbound.get("listen_port")));

        List<Object> outbounds = list(config.get("outbounds"));
        assertEquals(1, outbounds.size());
        Map<String, Object> outbound = map(outbounds.get(0));
        assertEquals("vless", outbound.get("type"));
        assertEquals("proxy", outbound.get("tag"));
        assertEquals("example.com", outbound.get("server"));
        assertEquals(443, number(outbound.get("server_port")));
        assertEquals("11111111-2222-3333-4444-555555555555", outbound.get("uuid"));
        assertEquals("xtls-rprx-vision", outbound.get("flow"));

        Map<String, Object> tls = map(outbound.get("tls"));
        assertEquals(Boolean.TRUE, tls.get("enabled"));
        assertEquals("www.example.com", tls.get("server_name"));
        Map<String, Object> reality = map(tls.get("reality"));
        assertEquals(Boolean.TRUE, reality.get("enabled"));
        assertEquals(publicKey, reality.get("public_key"));
        assertEquals("abcd1234", reality.get("short_id"));
        Map<String, Object> utls = map(tls.get("utls"));
        assertEquals(Boolean.TRUE, utls.get("enabled"));
        assertEquals("chrome", utls.get("fingerprint"));
        assertNull(outbound.get("transport"));
    }

    @Test
    public void testBuildVlessTlsWebSocketConfig() {
        ProxyNode node = ProxyNode.builder()
                .id("node-ws")
                .name("ws-node")
                .protocol(ProtocolType.VLESS)
                .server("ws.example.com")
                .port(443)
                .source(NodeSource.MANUAL)
                .uuid("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
                .transport("ws")
                .security("tls")
                .sni("ws.example.com")
                .wsPath("/ws-path")
                .wsHost("cdn.example.com")
                .alpn("h2,http/1.1")
                .build();

        Map<String, Object> outbound = firstOutbound(builder.build(node, 10080));

        assertEquals("vless", outbound.get("type"));
        Map<String, Object> tls = map(outbound.get("tls"));
        assertEquals(Boolean.TRUE, tls.get("enabled"));
        assertEquals("ws.example.com", tls.get("server_name"));
        assertEquals("[h2, http/1.1]", list(tls.get("alpn")).toString());
        Map<String, Object> transport = map(outbound.get("transport"));
        assertEquals("ws", transport.get("type"));
        assertEquals("/ws-path", transport.get("path"));
        assertEquals("cdn.example.com", map(transport.get("headers")).get("Host"));
    }

    @Test
    public void testBuildHysteria2Config() {
        String pinHex = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
        ProxyNode node = ProxyNode.builder()
                .id("node-hy2")
                .name("hy2-node")
                .protocol(ProtocolType.HYSTERIA2)
                .server("hy.example.com")
                .port(8443)
                .source(NodeSource.SUBSCRIPTION)
                .password("hy2-secret")
                .sni("hy.example.com")
                .obfsType("salamander")
                .obfsPassword("obfs-secret")
                .upMbps(100)
                .downMbps(200)
                .portHopping("35000-39000")
                .pinSha256(pinHex)
                .build();

        Map<String, Object> outbound = firstOutbound(builder.build(node, 10808));

        assertEquals("hysteria2", outbound.get("type"));
        assertEquals("proxy", outbound.get("tag"));
        assertEquals("hy.example.com", outbound.get("server"));
        assertEquals(8443, number(outbound.get("server_port")));
        assertEquals("hy2-secret", outbound.get("password"));
        assertEquals(100, number(outbound.get("up_mbps")));
        assertEquals(200, number(outbound.get("down_mbps")));

        Map<String, Object> obfs = map(outbound.get("obfs"));
        assertEquals("salamander", obfs.get("type"));
        assertEquals("obfs-secret", obfs.get("password"));

        List<Object> serverPorts = list(outbound.get("server_ports"));
        assertEquals(1, serverPorts.size());
        assertEquals("35000:39000", serverPorts.get(0));

        Map<String, Object> tls = map(outbound.get("tls"));
        assertEquals(Boolean.TRUE, tls.get("enabled"));
        assertEquals("hy.example.com", tls.get("server_name"));
        Object pin = tls.get("certificate_public_key_sha256");
        assertTrue("certificate_public_key_sha256 应为 Base64 字符串", pin instanceof String);
        byte[] decoded = Base64.getDecoder().decode((String) pin);
        assertEquals(32, decoded.length);
        assertEquals(0x00, decoded[0]);
        assertEquals((byte) 0x11, decoded[1]);
        assertEquals((byte) 0xff, decoded[31]);
    }

    @Test
    public void testBuildTrojanConfig() {
        ProxyNode node = ProxyNode.builder()
                .id("node-trojan")
                .name("trojan-node")
                .protocol(ProtocolType.TROJAN)
                .server("trojan.example.com")
                .port(443)
                .source(NodeSource.MANUAL)
                .password("trojan-secret")
                .sni("trojan.example.com")
                .allowInsecure(true)
                .alpn("h2,http/1.1")
                .build();

        Map<String, Object> outbound = firstOutbound(builder.build(node, 10809));

        assertEquals("trojan", outbound.get("type"));
        assertEquals("proxy", outbound.get("tag"));
        assertEquals("trojan-secret", outbound.get("password"));
        Map<String, Object> tls = map(outbound.get("tls"));
        assertEquals(Boolean.TRUE, tls.get("enabled"));
        assertEquals("trojan.example.com", tls.get("server_name"));
        assertEquals(Boolean.TRUE, tls.get("insecure"));
        assertEquals("[h2, http/1.1]", list(tls.get("alpn")).toString());
    }

    @Test
    public void testPasswordWithQuotesAndBackslashesIsEscaped() {
        String password = "pa\"ss\\word\nline\tend";
        ProxyNode node = ProxyNode.builder()
                .id("node-escape")
                .name("escape")
                .protocol(ProtocolType.TROJAN)
                .server("trojan.example.com")
                .port(443)
                .source(NodeSource.MANUAL)
                .password(password)
                .build();

        String json = builder.build(node, 1080);
        Map<String, Object> outbound = firstOutbound(json);

        assertEquals(password, outbound.get("password"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testNativeNodeRejected() {
        ProxyNode node = ProxyNode.builder()
                .id("native-trojan")
                .name("native")
                .protocol(ProtocolType.TROJAN)
                .server("example.com")
                .port(443)
                .source(NodeSource.NATIVE)
                .password("secret")
                .build();
        builder.build(node, 12345);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testNullProtocolRejected() {
        ProxyNode node = ProxyNode.builder()
                .id("node-null-protocol")
                .name("invalid")
                .server("example.com")
                .port(443)
                .source(NodeSource.MANUAL)
                .build();
        builder.build(node, 12345);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testNullNodeRejected() {
        builder.build(null, 12345);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testInvalidLocalPortRejected() {
        ProxyNode node = ProxyNode.builder()
                .id("node-port")
                .name("port")
                .protocol(ProtocolType.TROJAN)
                .server("example.com")
                .port(443)
                .source(NodeSource.MANUAL)
                .password("secret")
                .build();
        builder.build(node, 0);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        Object loaded = new Yaml(new SafeConstructor()).load(json);
        assertTrue("配置应为 JSON 对象", loaded instanceof Map);
        return (Map<String, Object>) loaded;
    }

    private static Map<String, Object> firstOutbound(String json) {
        Map<String, Object> config = parse(json);
        List<Object> outbounds = list(config.get("outbounds"));
        assertEquals(1, outbounds.size());
        return map(outbounds.get(0));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        assertTrue("期望 Map，实际: " + value, value instanceof Map);
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        assertTrue("期望 List，实际: " + value, value instanceof List);
        return (List<Object>) value;
    }

    private static int number(Object value) {
        assertTrue("期望 Number，实际: " + value, value instanceof Number);
        return ((Number) value).intValue();
    }

    private static String repeat(char ch, int count) {
        StringBuilder builder = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            builder.append(ch);
        }
        return builder.toString();
    }
}
