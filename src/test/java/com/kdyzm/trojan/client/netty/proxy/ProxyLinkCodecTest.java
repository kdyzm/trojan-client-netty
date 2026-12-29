package com.kdyzm.trojan.client.netty.proxy;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * 分享链接解析与 sing-box 出站映射的单元测试。
 */
public class ProxyLinkCodecTest {

    /**
     * 合法 32 字节 Reality 公钥的 URL-safe Base64（无 padding，43 字符）。
     */
    private static final String REALITY_PUBLIC_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY";

    /**
     * 64 位十六进制证书 pin。
     */
    private static final String PIN_SHA256_HEX =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static final ProxyCodecRegistry REGISTRY = new ProxyCodecRegistry();

    @Test
    public void testParseVlessRealityLinkAndSingBoxOutbound() {
        String link = "vless://11111111-2222-3333-4444-555555555555@jp.example.com:443"
                + "?encryption=none&security=reality&sni=www.microsoft.com&fp=chrome"
                + "&pbk=" + REALITY_PUBLIC_KEY + "&sid=1234&type=tcp&flow=xtls-rprx-vision"
                + "&headerType=none#JP%20Reality";

        ProxyNode node = REGISTRY.parseLink(link, "node-1");

        assertEquals("node-1", node.getId());
        assertEquals("JP Reality", node.getName());
        assertEquals(ProtocolType.VLESS, node.getProtocol());
        assertEquals(NodeSource.MANUAL, node.getSource());
        assertEquals("jp.example.com", node.getServer());
        assertEquals(443, node.getPort());
        assertEquals("11111111-2222-3333-4444-555555555555", node.getUuid());
        assertEquals("xtls-rprx-vision", node.getFlow());
        assertEquals("tcp", node.getTransport());
        assertEquals("reality", node.getSecurity());
        assertEquals("www.microsoft.com", node.getSni());
        assertEquals("chrome", node.getFingerprint());
        assertEquals(REALITY_PUBLIC_KEY, node.getPublicKey());
        assertEquals("1234", node.getShortId());
        assertFalse(node.isAllowInsecure());
        assertNull(node.getPassword());
        assertNull(node.getWsPath());
        assertNull(node.getWsHost());
        ProtocolValidator.validate(node);

        Map<String, Object> out = REGISTRY.codec(ProtocolType.VLESS).toSingBoxOutbound(node);

        assertEquals("vless", out.get("type"));
        assertEquals("proxy", out.get("tag"));
        assertEquals("jp.example.com", out.get("server"));
        assertEquals(Integer.valueOf(443), out.get("server_port"));
        assertEquals("11111111-2222-3333-4444-555555555555", out.get("uuid"));
        assertEquals("xtls-rprx-vision", out.get("flow"));

        Map<String, Object> tls = asMap(out.get("tls"));
        assertEquals(Boolean.TRUE, tls.get("enabled"));
        assertEquals("www.microsoft.com", tls.get("server_name"));
        assertEquals(Boolean.FALSE, tls.get("insecure"));

        Map<String, Object> utls = asMap(tls.get("utls"));
        assertEquals(Boolean.TRUE, utls.get("enabled"));
        assertEquals("chrome", utls.get("fingerprint"));

        Map<String, Object> reality = asMap(tls.get("reality"));
        assertEquals(Boolean.TRUE, reality.get("enabled"));
        assertEquals(REALITY_PUBLIC_KEY, reality.get("public_key"));
        assertEquals("1234", reality.get("short_id"));

        assertFalse(out.containsKey("transport"));
    }

    @Test
    public void testParseVlessTlsWebSocketLinkDefaults() {
        String link = "vless://11111111-2222-3333-4444-555555555555@ws.example.com:443"
                + "?security=tls&type=ws&sni=ws.example.com#WS%20TLS";

        ProxyNode node = REGISTRY.parseLink(link, "node-2");

        assertEquals("WS TLS", node.getName());
        assertEquals(ProtocolType.VLESS, node.getProtocol());
        assertEquals("ws.example.com", node.getServer());
        assertEquals(443, node.getPort());
        assertEquals("ws", node.getTransport());
        assertEquals("tls", node.getSecurity());
        assertEquals("ws.example.com", node.getSni());
        assertEquals("/", node.getWsPath());
        assertNull(node.getWsHost());
        assertNull(node.getFlow());
        assertNull(node.getFingerprint());
        assertFalse(node.isAllowInsecure());

        Map<String, Object> out = REGISTRY.codec(ProtocolType.VLESS).toSingBoxOutbound(node);

        Map<String, Object> tls = asMap(out.get("tls"));
        assertEquals(Boolean.TRUE, tls.get("enabled"));
        assertEquals("ws.example.com", tls.get("server_name"));
        assertEquals(Boolean.FALSE, tls.get("insecure"));
        assertFalse(tls.containsKey("reality"));

        Map<String, Object> utls = asMap(tls.get("utls"));
        assertEquals(Boolean.TRUE, utls.get("enabled"));
        assertEquals("chrome", utls.get("fingerprint"));

        Map<String, Object> transport = asMap(out.get("transport"));
        assertEquals("ws", transport.get("type"));
        assertEquals("/", transport.get("path"));
        assertFalse(transport.containsKey("headers"));
    }

    @Test
    public void testParseVlessWebSocketPathAndHost() {
        String link = "vless://11111111-2222-3333-4444-555555555555@ws.example.com:8443"
                + "?security=tls&type=ws&sni=cdn.example.com&fp=safari"
                + "&path=%2Fws%3Fed%3D2048&host=cdn.example.com#Custom%20WS";

        ProxyNode node = REGISTRY.parseLink(link, "node-3");

        assertEquals("Custom WS", node.getName());
        assertEquals("ws", node.getTransport());
        assertEquals("tls", node.getSecurity());
        assertEquals("/ws?ed=2048", node.getWsPath());
        assertEquals("cdn.example.com", node.getWsHost());
        assertEquals("safari", node.getFingerprint());

        Map<String, Object> out = REGISTRY.codec(ProtocolType.VLESS).toSingBoxOutbound(node);

        Map<String, Object> utls = asMap(asMap(out.get("tls")).get("utls"));
        assertEquals("safari", utls.get("fingerprint"));

        Map<String, Object> transport = asMap(out.get("transport"));
        assertEquals("ws", transport.get("type"));
        assertEquals("/ws?ed=2048", transport.get("path"));
        Map<String, Object> headers = asMap(transport.get("headers"));
        assertEquals("cdn.example.com", headers.get("Host"));
    }

    @Test
    public void testVlessWhitelistedAndUnknownParameters() {
        // 已知可忽略的参数（空值或无害值）应被接受
        ProxyNode node = REGISTRY.parseLink(
                "vless://11111111-2222-3333-4444-555555555555@host:443"
                        + "?encryption=none&headerType=none&quicSecurity=none&alpn=h2&type=tcp#ok",
                "node-4");
        assertEquals("ok", node.getName());
        assertEquals("h2", node.getAlpn());
        // 未知且为空的参数不阻断解析
        ProxyNode emptyUnknown = REGISTRY.parseLink(
                "vless://11111111-2222-3333-4444-555555555555@host:443?foo=#empty-unknown",
                "node-5");
        assertEquals("empty-unknown", emptyUnknown.getName());

        assertInvalidLink("vless://11111111-2222-3333-4444-555555555555@host:443?foo=bar#x",
                "不支持参数", "foo");
        assertInvalidLink("hysteria2://secret@host:443?foo=bar#x", "不支持参数", "foo");
        assertInvalidLink("trojan://secret@host:443?foo=bar#x", "不支持参数", "foo");
        assertInvalidLink("trojan://secret@host:443?insecure=1#x", "不支持参数", "insecure");
    }

    @Test
    public void testParseHysteria2LinkAndSingBoxOutbound() {
        String link = "hysteria2://secret@host:35000"
                + "?insecure=false&sni=example.com&mport=35000-39000"
                + "&pinSHA256=" + PIN_SHA256_HEX + "&sni=x#US%20Hy2";

        ProxyNode node = REGISTRY.parseLink(link, "hy2-1");

        assertEquals("hy2-1", node.getId());
        assertEquals("US Hy2", node.getName());
        assertEquals(ProtocolType.HYSTERIA2, node.getProtocol());
        assertEquals(NodeSource.MANUAL, node.getSource());
        assertEquals("host", node.getServer());
        assertEquals(35000, node.getPort());
        assertEquals("secret", node.getPassword());
        // 重复 query key 取最后一个值
        assertEquals("x", node.getSni());
        assertFalse(node.isAllowInsecure());
        assertEquals("35000-39000", node.getPortHopping());
        assertEquals(PIN_SHA256_HEX, node.getPinSha256());
        assertNull(node.getObfsType());
        assertNull(node.getObfsPassword());
        assertNull(node.getUpMbps());
        assertNull(node.getDownMbps());
        ProtocolValidator.validate(node);

        Map<String, Object> out = REGISTRY.codec(ProtocolType.HYSTERIA2).toSingBoxOutbound(node);

        assertEquals("hysteria2", out.get("type"));
        assertEquals("proxy", out.get("tag"));
        assertEquals("host", out.get("server"));
        assertEquals(Integer.valueOf(35000), out.get("server_port"));
        assertEquals("secret", out.get("password"));
        assertFalse(out.containsKey("up_mbps"));
        assertFalse(out.containsKey("down_mbps"));
        assertFalse(out.containsKey("obfs"));

        List<Object> serverPorts = asList(out.get("server_ports"));
        assertEquals(1, serverPorts.size());
        assertEquals("35000:39000", serverPorts.get(0));

        Map<String, Object> tls = asMap(out.get("tls"));
        assertEquals(Boolean.TRUE, tls.get("enabled"));
        assertEquals("x", tls.get("server_name"));
        assertEquals(Boolean.TRUE, tls.get("insecure"));
        assertFalse(tls.containsKey("certificate_public_key_sha256"));
    }

    @Test
    public void testHysteria2WithoutPinKeepsInsecureSetting() {
        ProxyNode node = REGISTRY.parseLink(
                "hysteria2://secret@host:443?sni=example.com&insecure=false#NoPin", "hy2-nopin");
        assertFalse(node.isAllowInsecure());
        Map<String, Object> out = REGISTRY.codec(ProtocolType.HYSTERIA2).toSingBoxOutbound(node);
        Map<String, Object> tls = asMap(out.get("tls"));
        assertEquals(Boolean.FALSE, tls.get("insecure"));
        assertFalse(tls.containsKey("certificate_public_key_sha256"));
    }

    @Test
    public void testParseHysteria2AliasWithObfsBandwidthAndIpv6() {
        String link = "hy2://p%40ss@[2001:db8::1]:443/"
                + "?sni=real.example.com&insecure=1&obfs=salamander&obfs-password=obfs+pw%21"
                + "&up=100&down=50&alpn=h3#Hy2%20IPv6";

        ProxyNode node = REGISTRY.parseLink(link, "hy2-2");

        assertEquals("hy2-2", node.getId());
        assertEquals("Hy2 IPv6", node.getName());
        assertEquals(ProtocolType.HYSTERIA2, node.getProtocol());
        assertEquals(NodeSource.MANUAL, node.getSource());
        assertEquals("2001:db8::1", node.getServer());
        assertEquals(443, node.getPort());
        assertEquals("p@ss", node.getPassword());
        assertEquals("real.example.com", node.getSni());
        assertTrue(node.isAllowInsecure());
        assertEquals("salamander", node.getObfsType());
        // query 中的 '+' 不应被解码为空格，同时 %21 正常解码
        assertEquals("obfs+pw!", node.getObfsPassword());
        assertEquals(Integer.valueOf(100), node.getUpMbps());
        assertEquals(Integer.valueOf(50), node.getDownMbps());
        assertEquals("h3", node.getAlpn());
        assertNull(node.getPortHopping());
        assertNull(node.getPinSha256());
        ProtocolValidator.validate(node);

        Map<String, Object> out = REGISTRY.codec(ProtocolType.HYSTERIA2).toSingBoxOutbound(node);

        assertEquals("hysteria2", out.get("type"));
        assertEquals("2001:db8::1", out.get("server"));
        assertEquals(Integer.valueOf(443), out.get("server_port"));
        assertEquals("p@ss", out.get("password"));
        assertEquals(Integer.valueOf(100), out.get("up_mbps"));
        assertEquals(Integer.valueOf(50), out.get("down_mbps"));
        assertFalse(out.containsKey("server_ports"));

        Map<String, Object> obfs = asMap(out.get("obfs"));
        assertEquals("salamander", obfs.get("type"));
        assertEquals("obfs+pw!", obfs.get("password"));

        Map<String, Object> tls = asMap(out.get("tls"));
        assertEquals(Boolean.TRUE, tls.get("enabled"));
        assertEquals("real.example.com", tls.get("server_name"));
        assertEquals(Boolean.TRUE, tls.get("insecure"));
        assertEquals(Arrays.asList("h3"), tls.get("alpn"));
        assertFalse(tls.containsKey("certificate_public_key_sha256"));
    }

    @Test
    public void testAlpnParsedNormalizedAndMapped() {
        String vlessLink = "vless://11111111-2222-3333-4444-555555555555@host:443"
                + "?security=tls&sni=example.com&alpn=%20h2%20,%20,%20http%2F1.1%20#ALPN";
        ProxyNode vless = REGISTRY.parseLink(vlessLink, "alpn-vless");
        assertEquals("h2,http/1.1", vless.getAlpn());
        Map<String, Object> vlessOut = REGISTRY.codec(ProtocolType.VLESS).toSingBoxOutbound(vless);
        assertEquals(Arrays.asList("h2", "http/1.1"), asMap(vlessOut.get("tls")).get("alpn"));

        // Reality 同样输出 tls.alpn
        ProxyNode reality = REGISTRY.parseLink(
                "vless://11111111-2222-3333-4444-555555555555@host:443"
                        + "?security=reality&sni=www.microsoft.com&pbk=" + REALITY_PUBLIC_KEY + "&alpn=h2#RealityAlpn",
                "alpn-reality");
        assertEquals("h2", reality.getAlpn());
        Map<String, Object> realityOut = REGISTRY.codec(ProtocolType.VLESS).toSingBoxOutbound(reality);
        assertEquals(Arrays.asList("h2"), asMap(realityOut.get("tls")).get("alpn"));

        // 全部为空项/空白项时视为未设置，不输出 alpn
        ProxyNode emptyAlpn = REGISTRY.parseLink(
                "vless://11111111-2222-3333-4444-555555555555@host:443?security=tls&alpn=%20,%20#EmptyAlpn",
                "alpn-empty");
        assertNull(emptyAlpn.getAlpn());
        Map<String, Object> emptyOut = REGISTRY.codec(ProtocolType.VLESS).toSingBoxOutbound(emptyAlpn);
        assertFalse(asMap(emptyOut.get("tls")).containsKey("alpn"));

        // security=none 时不启用 TLS，alpn 仅保留在节点上不输出 tls
        ProxyNode noneAlpn = REGISTRY.parseLink(
                "vless://11111111-2222-3333-4444-555555555555@host:443?security=none&alpn=h2#NoneAlpn",
                "alpn-none");
        assertEquals("h2", noneAlpn.getAlpn());
        Map<String, Object> noneOut = REGISTRY.codec(ProtocolType.VLESS).toSingBoxOutbound(noneAlpn);
        assertFalse(noneOut.containsKey("tls"));

        // Hysteria2 alpn 列表
        ProxyNode hy2 = REGISTRY.parseLink(
                "hysteria2://secret@host:443?alpn=%20h2%20,h3%20,%20#Hy2Alpn",
                "alpn-hy2");
        assertEquals("h2,h3", hy2.getAlpn());
        Map<String, Object> hy2Out = REGISTRY.codec(ProtocolType.HYSTERIA2).toSingBoxOutbound(hy2);
        assertEquals(Arrays.asList("h2", "h3"), asMap(hy2Out.get("tls")).get("alpn"));

        // Trojan alpn 参数不再被静默丢弃
        ProxyNode trojan = REGISTRY.parseLink(
                "trojan://secret@host:443?alpn=%20h2%20,http%2F1.1%20#TrojanAlpn",
                "alpn-trojan");
        assertEquals("h2,http/1.1", trojan.getAlpn());
        ProtocolValidator.validate(trojan);
        Map<String, Object> trojanOut = REGISTRY.codec(ProtocolType.TROJAN).toSingBoxOutbound(trojan);
        assertEquals(Arrays.asList("h2", "http/1.1"), asMap(trojanOut.get("tls")).get("alpn"));
        assertEquals(6, trojanOut.size());
    }

    @Test
    public void testHysteria2InvalidPinRejected() {
        assertInvalidLink("hysteria2://secret@host:443?pinSHA256=xyz#x", "pinSHA256");
        assertInvalidLink("hysteria2://secret@host:443?pinSHA256=1234#x", "pinSHA256");
        assertInvalidLink("hysteria2://secret@host:443?pinSHA256=" + PIN_SHA256_HEX + "00#x", "pinSHA256");

        ProxyNode badNode = ProxyNode.builder()
                .id("hy2-bad")
                .name("bad")
                .protocol(ProtocolType.HYSTERIA2)
                .server("host")
                .port(443)
                .source(NodeSource.MANUAL)
                .password("secret")
                .pinSha256("not-hex")
                .build();
        try {
            new Hysteria2Codec().toSingBoxOutbound(badNode);
            fail("期望 pinSha256 非法时映射失败");
        } catch (IllegalArgumentException e) {
            assertNotNull(e.getMessage());
            assertTrue("异常消息应包含 pinSHA256，实际为: " + e.getMessage(), e.getMessage().contains("pinSHA256"));
        }
    }

    @Test
    public void testParseTrojanLinkAndSingBoxOutbound() {
        String link = "trojan://p%40ss@tr.example.com:443?sni=tr.example.com&allowInsecure=1&type=tcp#US%20Trojan";

        ProxyNode node = REGISTRY.parseLink(link, "trojan-1");

        assertEquals("trojan-1", node.getId());
        assertEquals("US Trojan", node.getName());
        assertEquals(ProtocolType.TROJAN, node.getProtocol());
        assertEquals(NodeSource.MANUAL, node.getSource());
        assertEquals("tr.example.com", node.getServer());
        assertEquals(443, node.getPort());
        assertEquals("p@ss", node.getPassword());
        assertEquals("tr.example.com", node.getSni());
        assertTrue(node.isAllowInsecure());
        assertNull(node.getUuid());
        ProtocolValidator.validate(node);

        Map<String, Object> out = REGISTRY.codec(ProtocolType.TROJAN).toSingBoxOutbound(node);

        assertEquals(6, out.size());
        assertEquals("trojan", out.get("type"));
        assertEquals("proxy", out.get("tag"));
        assertEquals("tr.example.com", out.get("server"));
        assertEquals(Integer.valueOf(443), out.get("server_port"));
        assertEquals("p@ss", out.get("password"));

        Map<String, Object> tls = asMap(out.get("tls"));
        assertEquals(Boolean.TRUE, tls.get("enabled"));
        assertEquals("tr.example.com", tls.get("server_name"));
        assertEquals(Boolean.TRUE, tls.get("insecure"));

        // 未提供 sni 时不输出 server_name，默认 insecure=false
        ProxyNode minimal = REGISTRY.parseLink("trojan://secret@tr.example.com:443#Minimal", "trojan-2");
        assertNull(minimal.getSni());
        assertFalse(minimal.isAllowInsecure());
        Map<String, Object> minimalTls = asMap(REGISTRY.codec(ProtocolType.TROJAN).toSingBoxOutbound(minimal).get("tls"));
        assertEquals(Boolean.TRUE, minimalTls.get("enabled"));
        assertEquals(Boolean.FALSE, minimalTls.get("insecure"));
        assertFalse(minimalTls.containsKey("server_name"));
        assertFalse(minimalTls.containsKey("alpn"));
    }

    @Test
    public void testUnsupportedSchemeRejected() {
        assertInvalidLink("ss://YWVzLTEyOC1nY206cGFzc3dvcmQ@host:8388#SS", "不支持的协议", "ss");
        assertInvalidLink("http://host:80#x", "不支持的协议", "http");
        assertInvalidLink("not-a-link", "不支持的协议");

        // 直接调用 codec 时同样校验 scheme，且不泄露输入中的凭据
        try {
            new VlessCodec().parseLink("trojan://direct-secret@host:443#x", "id");
            fail("期望 VlessCodec 拒绝非 vless scheme");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("不支持的协议"));
            assertFalse(e.getMessage().contains("direct-secret"));
        }
        try {
            new Hysteria2Codec().parseLink(
                    "vless://11111111-2222-3333-4444-555555555555@host:443#x", "id");
            fail("期望 Hysteria2Codec 拒绝非 hysteria2/hy2 scheme");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("不支持的协议"));
        }
        assertEquals(ProtocolType.HYSTERIA2,
                new Hysteria2Codec().parseLink("hy2://secret@host:443#x", "id").getProtocol());
        assertEquals(ProtocolType.TROJAN,
                new TrojanCodec().parseLink("trojan://secret@host:443#x", "id").getProtocol());
    }

    @Test
    public void testMalformedLinkWithoutSchemeDoesNotLeakCredential() {
        String credential = "super-secret-password-123";
        IllegalArgumentException e = assertInvalidLink(credential + "@host:443#x",
                "不支持的协议", "缺少 scheme");
        assertFalse("异常消息不应包含凭据，实际为: " + e.getMessage(), e.getMessage().contains(credential));
        assertFalse("异常消息不应回显输入，实际为: " + e.getMessage(), e.getMessage().contains("host"));

        try {
            new VlessCodec().parseLink(credential + "@host:443#x", "id");
            fail("期望缺少 scheme 时解析失败");
        } catch (IllegalArgumentException direct) {
            assertTrue(direct.getMessage().contains("不支持的协议"));
            assertFalse(direct.getMessage().contains(credential));
        }
    }

    @Test
    public void testMalformedPercentEscapeWrappedWithoutLeakingValue() {
        IllegalArgumentException credentialError = assertInvalidLink(
                "vless://secret%ZZ@host:443#x", "URL 编码无效");
        assertNotNull(credentialError.getCause());
        assertFalse(credentialError.getMessage().contains("secret"));

        IllegalArgumentException queryError = assertInvalidLink(
                "vless://11111111-2222-3333-4444-555555555555@host:443?sni=bad%ZZ#x", "URL 编码无效");
        assertNotNull(queryError.getCause());
        assertFalse(queryError.getMessage().contains("bad"));
        assertFalse(queryError.getMessage().contains("Illegal hex"));
    }

    @Test
    public void testRegistrySchemeCaseInsensitiveNameFallbackAndCodecLookup() {
        ProxyNode vless = REGISTRY.parseLink(
                "VLESS://11111111-2222-3333-4444-555555555555@Host.Example.com:443?security=none#",
                "id-1");
        assertEquals(ProtocolType.VLESS, vless.getProtocol());
        assertEquals("Host.Example.com", vless.getServer());
        assertEquals(443, vless.getPort());
        assertEquals("Host.Example.com:443", vless.getName());
        assertEquals("none", vless.getSecurity());
        assertEquals("tcp", vless.getTransport());
        assertFalse(vless.isAllowInsecure());

        // fragment 中的 '+' 不应被解码为空格
        ProxyNode plus = REGISTRY.parseLink(
                "vless://11111111-2222-3333-4444-555555555555@host.example.com:443#A+B%20C",
                "id-2");
        assertEquals("A+B C", plus.getName());

        ProxyNode hy2 = REGISTRY.parseLink("Hy2://secret@hy.example.com:8443", "id-3");
        assertEquals(ProtocolType.HYSTERIA2, hy2.getProtocol());
        assertEquals("hy.example.com:8443", hy2.getName());
        assertEquals(NodeSource.MANUAL, hy2.getSource());

        ProxyNode trojan = REGISTRY.parseLink("TROJAN://secret@tr.example.com:443", "id-4");
        assertEquals(ProtocolType.TROJAN, trojan.getProtocol());
        assertEquals("tr.example.com:443", trojan.getName());

        assertEquals(ProtocolType.VLESS, REGISTRY.codec(ProtocolType.VLESS).protocol());
        assertEquals(ProtocolType.HYSTERIA2, REGISTRY.codec(ProtocolType.HYSTERIA2).protocol());
        assertEquals(ProtocolType.TROJAN, REGISTRY.codec(ProtocolType.TROJAN).protocol());
    }

    @Test
    public void testInvalidVlessValuesRejected() {
        assertInvalidLink("vless://11111111-2222-3333-4444-555555555555@host:443?type=grpc#x", "type");
        assertInvalidLink("vless://11111111-2222-3333-4444-555555555555@host:443?security=xtls#x", "security");
        assertInvalidLink("vless://11111111-2222-3333-4444-555555555555@host:443?encryption=aes#x", "encryption");
        assertInvalidLink("vless://11111111-2222-3333-4444-555555555555@host:443?headerType=http#x", "headerType");
        assertInvalidLink("vless://11111111-2222-3333-4444-555555555555@host:443?quicSecurity=reality#x", "quicSecurity");
        assertInvalidLink("vless://11111111-2222-3333-4444-555555555555@host:443?flow=xtls-rprx-direct#x", "flow");
        assertInvalidLink("vless://11111111-2222-3333-4444-555555555555@host:443?insecure=maybe#x", "insecure");
        assertInvalidLink("vless://@host:443#x", "uuid");
        assertInvalidLink("vless://11111111-2222-3333-4444-555555555555@host#x", "端口");
        assertInvalidLink("vless://11111111-2222-3333-4444-555555555555@host:70000#x", "端口");
        assertInvalidLink("vless://11111111-2222-3333-4444-555555555555@host:abc#x", "端口");
        assertInvalidLink("trojan://secret@host:443?type=ws#x", "type");
        assertInvalidLink("hysteria2://secret@host:443?up=abc#x", "up");
        assertInvalidLink("hysteria2://@host:443#x", "密码");
        assertInvalidLink("trojan://@host:443#x", "密码");
    }

    private static IllegalArgumentException assertInvalidLink(String link, String... expectedMessageParts) {
        try {
            REGISTRY.parseLink(link, "invalid-node");
            fail("期望解析失败，但成功了: " + link);
            return null;
        } catch (IllegalArgumentException e) {
            assertNotNull("异常消息不能为空", e.getMessage());
            for (String part : expectedMessageParts) {
                if (!e.getMessage().contains(part)) {
                    fail("异常消息应包含 [" + part + "]，实际为: " + e.getMessage());
                }
            }
            return e;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        assertTrue("期望为 Map，实际为: " + value, value instanceof Map);
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object value) {
        assertTrue("期望为 List，实际为: " + value, value instanceof List);
        return (List<Object>) value;
    }
}
