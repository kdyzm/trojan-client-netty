package com.kdyzm.trojan.client.netty.proxy;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

/**
 * 节点协议校验与协议枚举解析的单元测试。
 */
public class ProtocolValidatorTest {

    private static final String PIN_SHA256_HEX =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static ProxyNode.ProxyNodeBuilder baseVless() {
        return ProxyNode.builder()
                .id("vless-1")
                .name("香港 VLESS")
                .protocol(ProtocolType.VLESS)
                .server("hk.example.com")
                .port(443)
                .source(NodeSource.MANUAL)
                .uuid("11111111-2222-3333-4444-555555555555");
    }

    private static ProxyNode.ProxyNodeBuilder baseHysteria2() {
        return ProxyNode.builder()
                .id("hy2-1")
                .name("日本 Hysteria2")
                .protocol(ProtocolType.HYSTERIA2)
                .server("jp.example.com")
                .port(8443)
                .source(NodeSource.SUBSCRIPTION)
                .password("hy2-secret");
    }

    private static ProxyNode.ProxyNodeBuilder baseTrojan() {
        return ProxyNode.builder()
                .id("trojan-1")
                .name("美国 Trojan")
                .protocol(ProtocolType.TROJAN)
                .server("us.example.com")
                .port(443)
                .source(NodeSource.MANUAL)
                .password("trojan-secret");
    }

    private static void assertInvalid(ProxyNode node, String... keywords) {
        try {
            ProtocolValidator.validate(node);
            fail("期望校验失败，但通过了校验: " + node);
        } catch (IllegalArgumentException e) {
            String message = e.getMessage();
            assertNotNull("异常消息不能为空", message);
            for (String keyword : keywords) {
                if (!message.contains(keyword)) {
                    fail("异常消息应包含关键词 [" + keyword + "]，实际为: " + message);
                }
            }
        }
    }

    @Test
    public void testValidVlessRealityNode() {
        ProxyNode node = baseVless()
                .transport("tcp")
                .security("reality")
                .sni("www.microsoft.com")
                .publicKey("pub-key-value")
                .shortId("abcd")
                .flow("xtls-rprx-vision")
                .fingerprint("chrome")
                .allowInsecure(true)
                .build();
        ProtocolValidator.validate(node);
    }

    @Test
    public void testValidVlessWsTlsNode() {
        ProxyNode node = baseVless()
                .transport("ws")
                .security("tls")
                .wsPath("/ws")
                .wsHost("cdn.example.com")
                .sni("cdn.example.com")
                .build();
        ProtocolValidator.validate(node);
    }

    @Test
    public void testValidVlessNoneSecurityNode() {
        ProxyNode node = baseVless()
                .transport("tcp")
                .security("none")
                .build();
        ProtocolValidator.validate(node);
    }

    @Test
    public void testVlessMissingUuidRejected() {
        ProxyNode node = baseVless().uuid("  ").build();
        assertInvalid(node, "uuid");
    }

    @Test
    public void testVlessNullUuidRejected() {
        ProxyNode node = baseVless().uuid(null).build();
        assertInvalid(node, "uuid");
    }

    @Test
    public void testVlessInvalidTransportRejected() {
        ProxyNode node = baseVless().transport("grpc").build();
        assertInvalid(node, "transport");
    }

    @Test
    public void testVlessInvalidSecurityRejected() {
        ProxyNode node = baseVless().security("xtls").build();
        assertInvalid(node, "security");
    }

    @Test
    public void testVlessRealityMissingPublicKeyRejected() {
        ProxyNode node = baseVless()
                .security("reality")
                .sni("www.microsoft.com")
                .build();
        assertInvalid(node, "Reality", "publicKey");
    }

    @Test
    public void testVlessRealityMissingSniRejected() {
        ProxyNode node = baseVless()
                .security("reality")
                .publicKey("pub-key-value")
                .build();
        assertInvalid(node, "Reality", "sni");
    }

    @Test
    public void testPortZeroRejected() {
        ProxyNode node = baseTrojan().port(0).build();
        assertInvalid(node, "端口");
    }

    @Test
    public void testPortTooLargeRejected() {
        ProxyNode node = baseTrojan().port(65536).build();
        assertInvalid(node, "端口");
    }

    @Test
    public void testPortValidationAppliesToAllProtocols() {
        assertInvalid(baseVless().port(-1).build(), "端口");
        assertInvalid(baseHysteria2().port(70000).build(), "端口");
    }

    @Test
    public void testBlankNameRejected() {
        ProxyNode node = baseTrojan().name(" ").build();
        assertInvalid(node, "名称");
    }

    @Test
    public void testBlankServerRejected() {
        ProxyNode node = baseTrojan().server("").build();
        assertInvalid(node, "服务器");
    }

    @Test
    public void testMissingProtocolRejected() {
        ProxyNode node = baseTrojan().protocol(null).build();
        assertInvalid(node, "协议");
    }

    @Test
    public void testValidHysteria2NodeWithPortHoppingAndObfs() {
        ProxyNode node = baseHysteria2()
                .portHopping("35000-39000")
                .obfsType("salamander")
                .obfsPassword("obfs-secret")
                .upMbps(100)
                .downMbps(0)
                .pinSha256(PIN_SHA256_HEX)
                .build();
        ProtocolValidator.validate(node);
    }

    @Test
    public void testHysteria2PinSha256CaseInsensitiveAndBoundsAccepted() {
        ProxyNode uppercasePin = baseHysteria2()
                .pinSha256(PIN_SHA256_HEX.toUpperCase())
                .portHopping("1-65535")
                .build();
        ProtocolValidator.validate(uppercasePin);

        ProxyNode trimmedPin = baseHysteria2()
                .pinSha256("  " + PIN_SHA256_HEX + "  ")
                .build();
        ProtocolValidator.validate(trimmedPin);
    }

    @Test
    public void testHysteria2InvalidPinSha256Rejected() {
        assertInvalid(baseHysteria2().pinSha256("not-hex").build(), "pinSHA256");
        assertInvalid(baseHysteria2().pinSha256("1234").build(), "pinSHA256");
        assertInvalid(baseHysteria2().pinSha256(PIN_SHA256_HEX + "00").build(), "pinSHA256");
        assertInvalid(baseHysteria2().pinSha256(PIN_SHA256_HEX.substring(0, 63) + "g").build(), "pinSHA256");
    }

    @Test
    public void testHysteria2PortHoppingOutOfRangeRejected() {
        assertInvalid(baseHysteria2().portHopping("0-100").build(), "portHopping");
        assertInvalid(baseHysteria2().portHopping("100-65536").build(), "portHopping");
        assertInvalid(baseHysteria2().portHopping("65536-70000").build(), "portHopping");
    }

    @Test
    public void testVlessFlowRules() {
        ProtocolValidator.validate(baseVless()
                .security("tls")
                .flow("xtls-rprx-vision")
                .build());

        assertInvalid(baseVless().security("tls").flow("xtls-rprx-direct").build(), "flow");
        assertInvalid(baseVless().security("none").flow("xtls-rprx-vision").build(), "flow", "security");
        assertInvalid(baseVless().flow("xtls-rprx-vision").build(), "flow", "security");
        assertInvalid(baseVless().security("reality")
                .sni("www.microsoft.com")
                .publicKey("pub-key-value")
                .flow("bad-flow")
                .build(), "flow");
    }

    @Test
    public void testValidHysteria2WithoutOptionalFields() {
        ProxyNode node = baseHysteria2()
                .portHopping("")
                .upMbps(null)
                .downMbps(null)
                .build();
        ProtocolValidator.validate(node);
    }

    @Test
    public void testHysteria2MissingPasswordRejected() {
        ProxyNode node = baseHysteria2().password(null).build();
        assertInvalid(node, "password");
    }

    @Test
    public void testHysteria2PortHoppingReversedRejected() {
        ProxyNode node = baseHysteria2().portHopping("40000-30000").build();
        assertInvalid(node, "portHopping");
    }

    @Test
    public void testHysteria2PortHoppingMalformedRejected() {
        ProxyNode node = baseHysteria2().portHopping("abc").build();
        assertInvalid(node, "portHopping");
    }

    @Test
    public void testHysteria2NegativeBandwidthRejected() {
        assertInvalid(baseHysteria2().upMbps(-1).build(), "upMbps");
        assertInvalid(baseHysteria2().downMbps(-100).build(), "downMbps");
    }

    @Test
    public void testHysteria2ObfsTypeWithoutPasswordRejected() {
        ProxyNode node = baseHysteria2().obfsType("salamander").build();
        assertInvalid(node, "obfs");
    }

    @Test
    public void testTrojanMissingPasswordRejected() {
        ProxyNode node = baseTrojan().password(" ").build();
        assertInvalid(node, "password");
    }

    @Test
    public void testValidTrojanNode() {
        ProxyNode node = baseTrojan().sni("us.example.com").allowInsecure(true).build();
        ProtocolValidator.validate(node);
    }

    @Test
    public void testNullNodeRejected() {
        try {
            ProtocolValidator.validate(null);
            fail("期望 null 节点校验失败");
        } catch (IllegalArgumentException e) {
            assertNotNull(e.getMessage());
        }
    }

    @Test
    public void testProtocolTypeWireNameAndParse() {
        assertEquals("trojan", ProtocolType.TROJAN.wireName());
        assertEquals("vless", ProtocolType.VLESS.wireName());
        assertEquals("hysteria2", ProtocolType.HYSTERIA2.wireName());
        assertEquals(ProtocolType.HYSTERIA2, ProtocolType.parse("Hysteria2"));
        assertEquals(ProtocolType.VLESS, ProtocolType.parse(" vless "));
        assertEquals(ProtocolType.TROJAN, ProtocolType.parse("TROJAN"));
    }

    @Test
    public void testProtocolTypeParseIllegalValue() {
        try {
            ProtocolType.parse("bad");
            fail("期望非法协议名解析失败");
        } catch (IllegalArgumentException e) {
            assertNotNull(e.getMessage());
        }
        try {
            ProtocolType.parse(null);
            fail("期望 null 协议名解析失败");
        } catch (IllegalArgumentException e) {
            assertNotNull(e.getMessage());
        }
    }

    @Test
    public void testProxyNodeBuilderAndToBuilder() {
        ProxyNode original = baseVless()
                .transport("ws")
                .security("tls")
                .wsPath("/ws")
                .allowInsecure(false)
                .build();
        assertNotNull(original.getId());
        assertEquals("vless-1", original.getId());
        assertEquals(ProtocolType.VLESS, original.getProtocol());
        assertEquals(NodeSource.MANUAL, original.getSource());

        ProxyNode copy = original.toBuilder().name("新加坡 VLESS").port(8443).build();
        assertEquals("新加坡 VLESS", copy.getName());
        assertEquals(8443, copy.getPort());
        assertEquals("/ws", copy.getWsPath());
        assertEquals("香港 VLESS", original.getName());
        assertEquals(443, original.getPort());
    }
}
