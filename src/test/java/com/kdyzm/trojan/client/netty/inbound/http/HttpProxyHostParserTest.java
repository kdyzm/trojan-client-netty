package com.kdyzm.trojan.client.netty.inbound.http;

import com.kdyzm.trojan.client.netty.models.HostPort;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import org.junit.Test;

import static com.kdyzm.trojan.client.netty.inbound.http.HttpProxyInboundHandler.isUpgradeRequest;
import static com.kdyzm.trojan.client.netty.inbound.http.HttpProxyInboundHandler.normalizeForOriginServer;
import static com.kdyzm.trojan.client.netty.inbound.http.HttpProxyInboundHandler.parseHostHeader;
import static com.kdyzm.trojan.client.netty.inbound.http.HttpProxyInboundHandler.resolveTarget;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Host 头解析：IPv6 字面量 [::1]:443、域名、host:port、非法端口
 */
public class HttpProxyHostParserTest {

    private void assertHostPort(String header, String host, int port) {
        HostPort hp = parseHostHeader(header);
        assertEquals(host, hp.getHost());
        assertEquals(port, hp.getPort());
    }

    @Test
    public void testPlainDomain() {
        assertHostPort("example.com", "example.com", -1);
    }

    @Test
    public void testDomainWithPort() {
        assertHostPort("example.com:8080", "example.com", 8080);
    }

    @Test
    public void testIpv4WithPort() {
        assertHostPort("1.2.3.4:80", "1.2.3.4", 80);
    }

    @Test
    public void testIpv6LiteralWithPort() {
        // 修复前 split(":") 会把 [::1]:443 拆碎并抛 NumberFormatException
        assertHostPort("[::1]:443", "::1", 443);
    }

    @Test
    public void testIpv6LiteralWithoutPort() {
        assertHostPort("[2001:db8::1]", "2001:db8::1", -1);
    }

    @Test
    public void testWhitespaceTrimmed() {
        assertHostPort("  example.com:80  ", "example.com", 80);
    }

    @Test
    public void testInvalidPortFallsBackToMinusOne() {
        assertHostPort("example.com:abc", "example.com", -1);
        assertHostPort("example.com:0", "example.com", -1);
        assertHostPort("example.com:70000", "example.com", -1);
    }

    @Test
    public void testNullAndEmpty() {
        assertHostPort(null, "", -1);
        assertHostPort("", "", -1);
    }

    private void assertTarget(HttpMethod method, String uri, String hostHeader, String host, int port) {
        HostPort hp = resolveTarget(method, uri, hostHeader);
        assertEquals(host, hp.getHost());
        assertEquals(port, hp.getPort());
    }

    @Test
    public void testAbsoluteFormWithoutHostHeader() {
        assertTarget(HttpMethod.GET, "http://www.google.com/", null, "www.google.com", -1);
        assertTarget(HttpMethod.GET, "http://www.google.com:8080/a?b=1", null, "www.google.com", 8080);
    }

    @Test
    public void testAbsoluteFormIpv6() {
        HostPort hp = resolveTarget(HttpMethod.GET, "http://[::1]:8080/x", null);
        assertEquals("::1", hp.getHost());
        assertEquals(8080, hp.getPort());
    }

    @Test
    public void testAbsoluteFormWinsOverHostHeader() {
        assertTarget(HttpMethod.GET, "http://target.example/", "other.example:81", "target.example", -1);
    }

    @Test
    public void testOriginFormFallsBackToHostHeader() {
        assertTarget(HttpMethod.GET, "/path?q=1", "example.com:81", "example.com", 81);
    }

    @Test
    public void testConnectUsesAuthorityForm() {
        assertTarget(HttpMethod.CONNECT, "www.google.com:443", null, "www.google.com", 443);
        assertTarget(HttpMethod.CONNECT, "[::1]:8443", null, "::1", 8443);
    }

    @Test
    public void testConnectFallsBackToHostHeader() {
        assertTarget(HttpMethod.CONNECT, null, "www.google.com:443", "www.google.com", 443);
    }

    @Test
    public void testMissingTargetYieldsEmptyHost() {
        assertTarget(HttpMethod.GET, "/no-host", null, "", -1);
        assertTarget(HttpMethod.GET, "http://[bad/x", null, "", -1);
    }

    private DefaultHttpRequest request(String uri) {
        return new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, uri);
    }

    @Test
    public void testNormalizeAbsoluteFormToOriginForm() {
        DefaultHttpRequest req = request("http://192.168.3.106:10810/config?a=1#frag");
        req.headers().set("Proxy-Connection", "keep-alive");
        req.headers().set("Proxy-Authorization", "Basic xxx");

        normalizeForOriginServer(req);

        assertEquals("/config?a=1", req.uri());
        assertNull(req.headers().get("Proxy-Connection"));
        assertNull(req.headers().get("Proxy-Authorization"));
    }

    @Test
    public void testNormalizeRewritesHostFromAbsoluteForm() {
        DefaultHttpRequest req = request("http://target.example:8080/path");
        req.headers().set("Host", "other.example");
        normalizeForOriginServer(req);
        assertEquals("/path", req.uri());
        assertEquals("target.example:8080", req.headers().get("Host"));
    }

    @Test
    public void testNormalizeSynthesizesHostWhenMissing() {
        DefaultHttpRequest req = request("http://user:pass@[::1]:8080/p");
        normalizeForOriginServer(req);
        assertEquals("[::1]:8080", req.headers().get("Host"));
    }

    @Test
    public void testNormalizeNoPathAndUppercaseScheme() {
        DefaultHttpRequest noPath = request("http://example.com");
        normalizeForOriginServer(noPath);
        assertEquals("/", noPath.uri());

        DefaultHttpRequest upper = request("HTTP://example.com/a/b");
        normalizeForOriginServer(upper);
        assertEquals("/a/b", upper.uri());
    }

    @Test
    public void testNormalizeIpv6AndUserInfo() {
        DefaultHttpRequest req = request("http://user:pass@[::1]:8080/p?q=1");
        normalizeForOriginServer(req);
        assertEquals("/p?q=1", req.uri());
    }

    @Test
    public void testNormalizeLeavesOriginFormUnchanged() {
        DefaultHttpRequest req = request("/already/origin?x=1");
        normalizeForOriginServer(req);
        assertEquals("/already/origin?x=1", req.uri());
    }

    @Test
    public void testNormalizeKeepsMalformedUri() {
        DefaultHttpRequest req = request("http://[bad/x");
        normalizeForOriginServer(req);
        assertEquals("http://[bad/x", req.uri());
    }

    @Test
    public void testUpgradeDetection() {
        DefaultHttpRequest byUpgrade = request("/socket");
        byUpgrade.headers().set("Upgrade", "websocket");
        assertTrue(isUpgradeRequest(byUpgrade));

        DefaultHttpRequest byConnection = request("/socket");
        byConnection.headers().set("Connection", "keep-alive, Upgrade");
        assertTrue(isUpgradeRequest(byConnection));
    }
}
