package com.kdyzm.trojan.client.netty.proxy;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * 订阅内容解析、sourceKey 计算与去重的单元测试。
 */
public class SubscriptionParserTest {

    /**
     * 合法 32 字节 Reality 公钥的 URL-safe Base64（无 padding，43 字符）。
     */
    private static final String REALITY_PUBLIC_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY";

    private static final ProxyCodecRegistry REGISTRY = new ProxyCodecRegistry();

    private static final SubscriptionParser PARSER = new SubscriptionParser(REGISTRY);

    private static final String VLESS_REALITY_LINK =
            "vless://11111111-2222-3333-4444-555555555555@jp.example.com:443"
                    + "?encryption=none&security=reality&sni=www.microsoft.com&fp=chrome"
                    + "&pbk=" + REALITY_PUBLIC_KEY + "&sid=1234&type=tcp&flow=xtls-rprx-vision"
                    + "#JP%20Reality";

    private static final String VLESS_WS_LINK =
            "vless://66666666-7777-8888-9999-000000000000@ws.example.com:8443"
                    + "?security=tls&type=ws&sni=ws.example.com&path=%2Fws&host=cdn.example.com&alpn=h2"
                    + "#JP%20WS";

    private static final String HY2_LINK =
            "hysteria2://hy2pass@hy.example.com:35000"
                    + "?sni=hy.example.com&insecure=1&mport=35000-39000"
                    + "&obfs=salamander&obfs-password=obfs-secret&up=100&down=50&alpn=h3"
                    + "#JP%20Hy2";

    @Test
    public void testParseStandardBase64MultiLineContent() {
        String text = "# base64 comment\n\n"
                + VLESS_REALITY_LINK + "\n"
                + VLESS_WS_LINK + "\n"
                + HY2_LINK;
        String encoded = Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
        assertTrue("样本应带标准 Base64 padding", encoded.endsWith("="));
        String wrapped = wrap(encoded, 64, "\r\n");

        ParsedSubscription result = PARSER.parse(wrapped);

        assertEquals(3, result.getTotalLines());
        assertTrue(result.getUnsupported().isEmpty());
        assertEquals(3, result.getNodes().size());

        ProxyNode reality = result.getNodes().get(0);
        assertEquals("JP Reality", reality.getName());
        assertEquals(ProtocolType.VLESS, reality.getProtocol());
        assertEquals(NodeSource.SUBSCRIPTION, reality.getSource());
        assertNull(reality.getSubscriptionId());
        assertEquals("jp.example.com", reality.getServer());
        assertEquals(443, reality.getPort());
        assertEquals("11111111-2222-3333-4444-555555555555", reality.getUuid());
        assertEquals("xtls-rprx-vision", reality.getFlow());
        assertEquals("reality", reality.getSecurity());
        assertEquals("tcp", reality.getTransport());
        assertEquals("www.microsoft.com", reality.getSni());
        assertEquals("chrome", reality.getFingerprint());
        assertEquals(REALITY_PUBLIC_KEY, reality.getPublicKey());
        assertEquals("1234", reality.getShortId());
        assertTrue(reality.getSourceKey().matches("sha256:[0-9a-f]{64}"));
        ProtocolValidator.validate(reality);

        ProxyNode ws = result.getNodes().get(1);
        assertEquals("JP WS", ws.getName());
        assertEquals(ProtocolType.VLESS, ws.getProtocol());
        assertEquals(NodeSource.SUBSCRIPTION, ws.getSource());
        assertEquals("ws.example.com", ws.getServer());
        assertEquals(8443, ws.getPort());
        assertEquals("66666666-7777-8888-9999-000000000000", ws.getUuid());
        assertEquals("ws", ws.getTransport());
        assertEquals("tls", ws.getSecurity());
        assertEquals("ws.example.com", ws.getSni());
        assertEquals("/ws", ws.getWsPath());
        assertEquals("cdn.example.com", ws.getWsHost());
        assertEquals("h2", ws.getAlpn());
        assertTrue(ws.getSourceKey().matches("sha256:[0-9a-f]{64}"));
        ProtocolValidator.validate(ws);

        ProxyNode hy2 = result.getNodes().get(2);
        assertEquals("JP Hy2", hy2.getName());
        assertEquals(ProtocolType.HYSTERIA2, hy2.getProtocol());
        assertEquals(NodeSource.SUBSCRIPTION, hy2.getSource());
        assertEquals("hy.example.com", hy2.getServer());
        assertEquals(35000, hy2.getPort());
        assertEquals("hy2pass", hy2.getPassword());
        assertEquals("hy.example.com", hy2.getSni());
        assertTrue(hy2.isAllowInsecure());
        assertEquals("35000-39000", hy2.getPortHopping());
        assertEquals("salamander", hy2.getObfsType());
        assertEquals("obfs-secret", hy2.getObfsPassword());
        assertEquals(Integer.valueOf(100), hy2.getUpMbps());
        assertEquals(Integer.valueOf(50), hy2.getDownMbps());
        assertEquals("h3", hy2.getAlpn());
        assertTrue(hy2.getSourceKey().matches("sha256:[0-9a-f]{64}"));
        ProtocolValidator.validate(hy2);

        Set<String> ids = new HashSet<>();
        Set<String> keys = new HashSet<>();
        for (ProxyNode node : result.getNodes()) {
            assertNotNull(node.getId());
            assertTrue(ids.add(node.getId()));
            assertTrue(keys.add(node.getSourceKey()));
        }
    }

    @Test
    public void testParseUrlSafeBase64WithoutPaddingAndCrlf() {
        String vlessUrlSafeLink =
                "vless://11111111-2222-3333-4444-555555555555@jp.example.com:443"
                        + "?security=reality&sni=www.microsoft.com&fp=chrome"
                        + "&pbk=" + REALITY_PUBLIC_KEY + "&sid=1234&type=tcp&flow=xtls-rprx-vision"
                        + "#A?~";
        String hy2UrlSafeLink =
                "hysteria2://secret@hy.example.com:8443?sni=hy.example.com&alpn=h3#KR";
        String text = vlessUrlSafeLink + "\r\n# comment\r\n\r\n" + hy2UrlSafeLink;
        String encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(text.getBytes(StandardCharsets.UTF_8));
        assertFalse("URL-safe 样本不应带 padding", encoded.contains("="));
        assertTrue("URL-safe 样本应包含 - 或 _ 以覆盖回退解码",
                encoded.contains("-") || encoded.contains("_"));
        assertEquals("URL-safe 样本长度应需要补齐 padding", 3, encoded.length() % 4);
        String wrapped = wrap(encoded, 76, "\r\n");

        ParsedSubscription result = PARSER.parse(wrapped);

        assertEquals(2, result.getTotalLines());
        assertTrue(result.getUnsupported().isEmpty());
        assertEquals(2, result.getNodes().size());

        ProxyNode vless = result.getNodes().get(0);
        assertEquals("A?~", vless.getName());
        assertEquals(ProtocolType.VLESS, vless.getProtocol());
        assertEquals(NodeSource.SUBSCRIPTION, vless.getSource());
        assertEquals("jp.example.com", vless.getServer());
        assertEquals("reality", vless.getSecurity());
        assertEquals("xtls-rprx-vision", vless.getFlow());
        assertEquals(REALITY_PUBLIC_KEY, vless.getPublicKey());
        assertTrue(vless.getSourceKey().matches("sha256:[0-9a-f]{64}"));

        ProxyNode hy2 = result.getNodes().get(1);
        assertEquals("KR", hy2.getName());
        assertEquals(ProtocolType.HYSTERIA2, hy2.getProtocol());
        assertEquals("secret", hy2.getPassword());
        assertEquals("hy.example.com", hy2.getSni());
        assertEquals("h3", hy2.getAlpn());
        assertTrue(hy2.getSourceKey().matches("sha256:[0-9a-f]{64}"));
    }

    @Test
    public void testParsePlainTextWithBlankAndCommentLines() {
        String content = "\r\n  # indented comment\r\n\r\n"
                + VLESS_REALITY_LINK + "\r\n"
                + "   \r\n"
                + "  " + HY2_LINK + "  \r\n";

        ParsedSubscription result = PARSER.parse(content);

        assertEquals(2, result.getTotalLines());
        assertTrue(result.getUnsupported().isEmpty());
        assertEquals(2, result.getNodes().size());
        assertEquals("JP Reality", result.getNodes().get(0).getName());
        assertEquals(ProtocolType.VLESS, result.getNodes().get(0).getProtocol());
        assertEquals(NodeSource.SUBSCRIPTION, result.getNodes().get(0).getSource());
        assertEquals("JP Hy2", result.getNodes().get(1).getName());
        assertEquals(ProtocolType.HYSTERIA2, result.getNodes().get(1).getProtocol());
        assertEquals(NodeSource.SUBSCRIPTION, result.getNodes().get(1).getSource());
    }

    @Test
    public void testSourceKeyIgnoresNameAndDeduplicatesIdenticalConnections() {
        String base = "vless://11111111-2222-3333-4444-555555555555@jp.example.com:443"
                + "?security=reality&sni=www.microsoft.com&flow=xtls-rprx-vision"
                + "&pbk=" + REALITY_PUBLIC_KEY + "&sid=1234";
        ProxyNode nodeA = PARSER.parse(base + "#Name%20A").getNodes().get(0);
        ProxyNode nodeB = PARSER.parse(base + "#Name%20B").getNodes().get(0);

        assertEquals("Name A", nodeA.getName());
        assertEquals("Name B", nodeB.getName());
        assertNotEquals(nodeA.getId(), nodeB.getId());
        assertEquals(SourceKeys.canonical(nodeA), SourceKeys.canonical(nodeB));
        assertEquals(SourceKeys.compute(nodeA, 0), nodeA.getSourceKey());
        assertEquals(SourceKeys.compute(nodeB, 0), nodeB.getSourceKey());
        assertEquals(nodeA.getSourceKey(), nodeB.getSourceKey());

        // 同一订阅中三条完全相同的连接：基础 key 相同，第二、第三条追加 #2/#3
        String duplicated = base + "#Name%20A\n" + base + "#Name%20B\n" + base + "#Name%20C";
        ParsedSubscription result = PARSER.parse(duplicated);

        assertEquals(3, result.getTotalLines());
        assertTrue(result.getUnsupported().isEmpty());
        assertEquals(3, result.getNodes().size());
        String baseKey = SourceKeys.compute(result.getNodes().get(0), 0);
        assertEquals(baseKey, result.getNodes().get(0).getSourceKey());
        assertEquals(baseKey + "#2", result.getNodes().get(1).getSourceKey());
        assertEquals(baseKey + "#3", result.getNodes().get(2).getSourceKey());
        assertEquals(baseKey, SourceKeys.compute(result.getNodes().get(1), 0));
        assertEquals(baseKey, SourceKeys.compute(result.getNodes().get(2), 0));
        assertEquals("Name A", result.getNodes().get(0).getName());
        assertEquals("Name B", result.getNodes().get(1).getName());
        assertEquals("Name C", result.getNodes().get(2).getName());
        for (ProxyNode node : result.getNodes()) {
            assertEquals(NodeSource.SUBSCRIPTION, node.getSource());
        }
    }

    @Test
    public void testUnsupportedLinesReportedWithoutDroppingValidLines() {
        String ssLink = "ss://YWVzLTEyOC1nY206cGFzc3dvcmQ@host:8388#SS";
        String unknownParamLink =
                "vless://11111111-2222-3333-4444-555555555555@bad.example.com:443"
                        + "?security=tls&foo=bar#BadParam";
        String garbageLine = "not-a-link";
        String content = "# header\n"
                + VLESS_REALITY_LINK + "\n"
                + ssLink + "\n"
                + unknownParamLink + "\n"
                + HY2_LINK + "\n"
                + garbageLine;

        ParsedSubscription result = PARSER.parse(content);

        assertEquals(5, result.getTotalLines());
        assertEquals(2, result.getNodes().size());
        assertEquals("JP Reality", result.getNodes().get(0).getName());
        assertEquals("JP Hy2", result.getNodes().get(1).getName());
        assertEquals(3, result.getUnsupported().size());
        assertEquals(result.getTotalLines(), result.getNodes().size() + result.getUnsupported().size());

        ParsedSubscription.UnsupportedLine ssLine = result.getUnsupported().get(0);
        assertEquals(3, ssLine.getLineNumber());
        assertEquals("ss", ssLine.getScheme());
        assertTrue("reason 应含 scheme，实际为: " + ssLine.getReason(),
                ssLine.getReason().contains("ss"));
        assertTrue("reason 应说明不可解析，实际为: " + ssLine.getReason(),
                ssLine.getReason().contains("不可解析"));

        ParsedSubscription.UnsupportedLine paramLine = result.getUnsupported().get(1);
        assertEquals(4, paramLine.getLineNumber());
        assertEquals("vless", paramLine.getScheme());
        assertTrue("未知参数应报不支持参数，实际为: " + paramLine.getReason(),
                paramLine.getReason().contains("不可解析（不支持参数"));
        assertTrue("reason 应包含参数名，实际为: " + paramLine.getReason(),
                paramLine.getReason().contains("foo"));

        ParsedSubscription.UnsupportedLine noSchemeLine = result.getUnsupported().get(2);
        assertEquals(6, noSchemeLine.getLineNumber());
        assertEquals("", noSchemeLine.getScheme());
        assertTrue(noSchemeLine.getReason().contains("不可解析"));
        assertTrue(noSchemeLine.getReason().contains("缺少 scheme"));
    }

    @Test
    public void testDuplicateNamesDeduplicatedWithNumericSuffix() {
        String vless = "vless://11111111-2222-3333-4444-555555555555@host-one.example.com:443"
                + "?security=tls&sni=host-one.example.com#Node";
        String hy2 = "hysteria2://secret@host-two.example.com:8443?sni=host-two.example.com#Node";
        String trojan = "trojan://secret@host-three.example.com:443?sni=host-three.example.com#Node";

        ParsedSubscription result = PARSER.parse(vless + "\n" + hy2 + "\n" + trojan);

        assertEquals(3, result.getTotalLines());
        assertTrue(result.getUnsupported().isEmpty());
        assertEquals(3, result.getNodes().size());
        assertEquals("Node", result.getNodes().get(0).getName());
        assertEquals("Node #2", result.getNodes().get(1).getName());
        assertEquals("Node #3", result.getNodes().get(2).getName());

        Set<String> keys = new HashSet<>();
        for (ProxyNode node : result.getNodes()) {
            assertEquals(NodeSource.SUBSCRIPTION, node.getSource());
            assertTrue("不同连接的 sourceKey 应互不相同", keys.add(node.getSourceKey()));
        }
    }

    @Test
    public void testLeadingUtf8BomStrippedForPlainTextAndBase64() {
        String bom = String.valueOf((char) 0xFEFF);
        ParsedSubscription plain = PARSER.parse(bom + VLESS_REALITY_LINK);
        assertEquals(1, plain.getTotalLines());
        assertTrue(plain.getUnsupported().isEmpty());
        assertEquals(1, plain.getNodes().size());
        assertEquals("JP Reality", plain.getNodes().get(0).getName());
        assertEquals(ProtocolType.VLESS, plain.getNodes().get(0).getProtocol());
        assertEquals("jp.example.com", plain.getNodes().get(0).getServer());

        String base64Text = "# comment\n" + HY2_LINK;
        String encoded = Base64.getEncoder().encodeToString(base64Text.getBytes(StandardCharsets.UTF_8));
        ParsedSubscription decoded = PARSER.parse(bom + encoded);
        assertEquals(1, decoded.getTotalLines());
        assertTrue(decoded.getUnsupported().isEmpty());
        assertEquals(1, decoded.getNodes().size());
        assertEquals("JP Hy2", decoded.getNodes().get(0).getName());
        assertEquals(ProtocolType.HYSTERIA2, decoded.getNodes().get(0).getProtocol());
    }

    @Test
    public void testCommentOnlyPlainTextReturnsEmptyResult() {
        String bom = String.valueOf((char) 0xFEFF);
        ParsedSubscription withBom = PARSER.parse(bom + "# only comment\r\n   # second comment\n\t\n");
        assertTrue(withBom.getNodes().isEmpty());
        assertTrue(withBom.getUnsupported().isEmpty());
        assertEquals(0, withBom.getTotalLines());

        ParsedSubscription plain = PARSER.parse("# comment\n\n  # another\n");
        assertTrue(plain.getNodes().isEmpty());
        assertTrue(plain.getUnsupported().isEmpty());
        assertEquals(0, plain.getTotalLines());
    }

    @Test
    public void testEmptyAndInvalidContent() {
        ParsedSubscription empty = PARSER.parse("");
        assertTrue(empty.getNodes().isEmpty());
        assertTrue(empty.getUnsupported().isEmpty());
        assertEquals(0, empty.getTotalLines());

        ParsedSubscription blank = PARSER.parse("  \r\n\t \r\n");
        assertTrue(blank.getNodes().isEmpty());
        assertTrue(blank.getUnsupported().isEmpty());
        assertEquals(0, blank.getTotalLines());

        assertParseFailure("!!!not-base64!!!");
        assertParseFailure("not base64 with spaces @@@");
        // 合法 Base64 但解码结果不是合法 UTF-8 文本
        assertParseFailure(Base64.getEncoder().encodeToString(new byte[]{(byte) 0xff, (byte) 0xfe}));
        assertParseFailure(null);
    }

    @Test
    public void testSourceKeysCanonicalFieldsAndDigest() throws Exception {
        ProxyNode base = ProxyNode.builder()
                .id("id-1")
                .name("Name One")
                .protocol(ProtocolType.VLESS)
                .server("Host.Example.com")
                .port(443)
                .source(NodeSource.MANUAL)
                .uuid("11111111-2222-3333-4444-555555555555")
                .transport("tcp")
                .security("reality")
                .sni("www.microsoft.com")
                .publicKey(REALITY_PUBLIC_KEY)
                .shortId("1234")
                .flow("xtls-rprx-vision")
                .fingerprint("chrome")
                .alpn("h2")
                .build();

        ProxyNode renamedAndLowercase = base.toBuilder()
                .id("id-2")
                .name("Name Two")
                .server("host.example.com")
                .build();
        assertEquals(SourceKeys.canonical(base), SourceKeys.canonical(renamedAndLowercase));
        assertEquals(SourceKeys.compute(base, 0), SourceKeys.compute(renamedAndLowercase, 0));

        String canonical = SourceKeys.canonical(base);
        String[] fields = canonical.split("\n", -1);
        assertEquals("vless", fields[0]);
        assertEquals("host.example.com", fields[1]);
        assertEquals("443", fields[2]);
        assertEquals("11111111-2222-3333-4444-555555555555", fields[3]);
        assertFalse(canonical.contains("Name One"));
        assertFalse(canonical.contains("id-1"));
        assertTrue(canonical.contains("h2"));

        // alpn 属于连接语义字段，必须参与 canonical 与 sourceKey
        ProxyNode differentAlpn = base.toBuilder().alpn("h2,http/1.1").build();
        assertNotEquals(canonical, SourceKeys.canonical(differentAlpn));
        assertNotEquals(SourceKeys.compute(base, 0), SourceKeys.compute(differentAlpn, 0));

        // 其它协议语义字段与凭据参与 key
        assertNotEquals(SourceKeys.compute(base, 0),
                SourceKeys.compute(base.toBuilder().sni("other.example.com").build(), 0));
        assertNotEquals(SourceKeys.compute(base, 0),
                SourceKeys.compute(base.toBuilder().uuid("22222222-2222-3333-4444-555555555555").build(), 0));

        ProxyNode hy2 = ProxyNode.builder()
                .id("hy2-1")
                .name("Hy2")
                .protocol(ProtocolType.HYSTERIA2)
                .server("hy.example.com")
                .port(443)
                .password("secret")
                .alpn("h3")
                .build();
        assertNotEquals(SourceKeys.compute(hy2, 0),
                SourceKeys.compute(hy2.toBuilder().alpn("h2").build(), 0));
        assertNotEquals(SourceKeys.compute(hy2, 0),
                SourceKeys.compute(hy2.toBuilder().password("secret-2").build(), 0));
        assertNotEquals(SourceKeys.compute(hy2, 0),
                SourceKeys.compute(hy2.toBuilder().server("other.example.com").build(), 0));

        // 第 1 个无后缀，第 2/3 个追加 #2/#3
        String first = SourceKeys.compute(base, 0);
        assertTrue(first.matches("sha256:[0-9a-f]{64}"));
        assertEquals(first, SourceKeys.compute(base, 0));
        assertEquals(first + "#2", SourceKeys.compute(base, 1));
        assertEquals(first + "#3", SourceKeys.compute(base, 2));

        // 独立计算 SHA-256 小写十六进制校验摘要格式
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte b : hash) {
            hex.append(String.format("%02x", b & 0xff));
        }
        assertEquals("sha256:" + hex, first);
    }

    @Test
    public void testSourceKeysRejectsNullNodeAndNegativeIndex() {
        try {
            SourceKeys.canonical(null);
            fail("期望空节点校验失败");
        } catch (IllegalArgumentException e) {
            assertNotNull(e.getMessage());
        }
        ProxyNode node = ProxyNode.builder()
                .protocol(ProtocolType.TROJAN)
                .server("tr.example.com")
                .port(443)
                .password("secret")
                .build();
        try {
            SourceKeys.compute(node, -1);
            fail("期望负数出现序号校验失败");
        } catch (IllegalArgumentException e) {
            assertNotNull(e.getMessage());
        }
    }

    private static void assertParseFailure(String content) {
        try {
            PARSER.parse(content);
            fail("期望订阅内容解析失败: " + content);
        } catch (IllegalArgumentException e) {
            assertEquals("订阅内容无法解析", e.getMessage());
        }
    }

    private static String wrap(String value, int lineLength, String separator) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < value.length(); i += lineLength) {
            if (builder.length() > 0) {
                builder.append(separator);
            }
            builder.append(value, i, Math.min(value.length(), i + lineLength));
        }
        return builder.toString();
    }
}
