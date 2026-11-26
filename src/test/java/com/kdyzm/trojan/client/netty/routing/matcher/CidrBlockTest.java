package com.kdyzm.trojan.client.netty.routing.matcher;

import org.junit.Test;

import java.math.BigInteger;
import java.net.InetAddress;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class CidrBlockTest {

    private static BigInteger bigInt(String address) throws Exception {
        return new BigInteger(1, InetAddress.getByName(address).getAddress());
    }

    @Test
    public void testIpv4Contains() throws Exception {
        CidrBlock block = CidrBlock.parse("192.168.0.0/16");
        assertTrue(block.contains(InetAddress.getByName("192.168.1.10")));
        assertTrue(block.contains(InetAddress.getByName("192.168.255.255")));
        assertFalse(block.contains(InetAddress.getByName("192.169.0.1")));
    }

    @Test
    public void testIpv6Contains() throws Exception {
        CidrBlock block = CidrBlock.parse("2001:db8::/32");
        assertTrue(block.contains(InetAddress.getByName("2001:db8::1")));
        assertFalse(block.contains(InetAddress.getByName("2001:db9::1")));
    }

    @Test
    public void testMixedFamilyNeverMatches() throws Exception {
        CidrBlock block = CidrBlock.parse("10.0.0.0/8");
        assertFalse(block.contains(InetAddress.getByName("2001:db8::1")));
    }

    @Test
    public void testInvalidPrefixRejected() {
        try {
            CidrBlock.parse("10.0.0.0/33");
            fail("应当拒绝非法前缀");
        } catch (IllegalArgumentException e) {
            assertEquals(true, e.getMessage().contains("前缀"));
        }
    }

    @Test
    public void testRangeBounds() {
        CidrBlock block = CidrBlock.parse("10.0.0.0/24");
        assertEquals("167772160", block.startAddress().toString());
        assertEquals("167772415", block.endAddress().toString());
    }

    @Test
    public void testNonAlignedIpv4RangeIsNetworkAddress() throws Exception {
        CidrBlock block = CidrBlock.parse("10.0.0.5/24");
        assertEquals("167772160", block.startAddress().toString());
        assertEquals("167772415", block.endAddress().toString());
        assertTrue(block.contains(InetAddress.getByName("10.0.0.5")));
        assertTrue(block.contains(InetAddress.getByName("10.0.0.255")));
        assertFalse(block.contains(InetAddress.getByName("10.0.1.0")));
    }

    @Test
    public void testNonAlignedIpv6RangeIsNetworkAddress() throws Exception {
        CidrBlock block = CidrBlock.parse("2001:db8::1/32");
        assertEquals(bigInt("2001:db8::"), block.startAddress());
        assertEquals(bigInt("2001:db8:ffff:ffff:ffff:ffff:ffff:ffff"), block.endAddress());
        assertTrue(block.contains(InetAddress.getByName("2001:db8::1")));
        assertFalse(block.contains(InetAddress.getByName("2001:db9::")));
    }

    @Test
    public void testZeroPrefixCoversWholeFamily() throws Exception {
        CidrBlock v4 = CidrBlock.parse("1.2.3.4/0");
        assertEquals(BigInteger.ZERO, v4.startAddress());
        assertEquals(new BigInteger("4294967295"), v4.endAddress());
        assertTrue(v4.contains(InetAddress.getByName("1.2.3.4")));

        CidrBlock v6 = CidrBlock.parse("2001:db8::1/0");
        assertEquals(BigInteger.ZERO, v6.startAddress());
        assertEquals(BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE), v6.endAddress());
        assertTrue(v6.contains(InetAddress.getByName("2001:db8::1")));
    }
}
