package com.kdyzm.trojan.client.netty.routing.matcher;

import io.netty.util.NetUtil;
import lombok.Getter;

import java.math.BigInteger;
import java.net.InetAddress;
import java.net.UnknownHostException;

@Getter
public final class CidrBlock {

    private final byte[] address;
    private final int prefixLength;

    private CidrBlock(byte[] address, int prefixLength) {
        int bits = address.length * 8;
        if (address.length != 4 && address.length != 16) {
            throw new IllegalArgumentException("CIDR 地址必须是 IPv4 或 IPv6");
        }
        if (prefixLength < 0 || prefixLength > bits) {
            throw new IllegalArgumentException("CIDR 前缀长度非法: " + prefixLength);
        }
        this.address = maskHostBits(address, prefixLength);
        this.prefixLength = prefixLength;
    }

    /**
     * 将主机位清零，保证内部保存的是网络地址。
     * 前缀位保持不变，因此 contains() 的匹配语义不受影响。
     */
    private static byte[] maskHostBits(byte[] address, int prefixLength) {
        byte[] masked = address.clone();
        int fullBytes = prefixLength / 8;
        int remainder = prefixLength % 8;
        if (remainder > 0) {
            masked[fullBytes] &= (byte) (0xFF << (8 - remainder));
            fullBytes++;
        }
        for (int i = fullBytes; i < masked.length; i++) {
            masked[i] = 0;
        }
        return masked;
    }

    public static CidrBlock parse(String value) {
        int slash = value.lastIndexOf('/');
        if (slash <= 0 || slash == value.length() - 1) {
            throw new IllegalArgumentException("CIDR 格式应为 address/prefix");
        }
        String addressText = value.substring(0, slash).trim();
        String prefixText = value.substring(slash + 1).trim();
        if (!NetUtil.isValidIpV4Address(addressText) && !NetUtil.isValidIpV6Address(addressText)) {
            throw new IllegalArgumentException("CIDR 地址非法: " + addressText);
        }
        int prefix;
        try {
            prefix = Integer.parseInt(prefixText);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("CIDR 前缀非法: " + prefixText);
        }
        try {
            return new CidrBlock(InetAddress.getByName(addressText).getAddress(), prefix);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("CIDR 地址非法: " + addressText);
        }
    }

    public static CidrBlock fromBytes(byte[] address, int prefixLength) {
        return new CidrBlock(address, prefixLength);
    }

    public int bitLength() {
        return address.length * 8;
    }

    public boolean contains(InetAddress inetAddress) {
        byte[] other = inetAddress.getAddress();
        if (other.length != address.length) {
            return false;
        }
        int fullBytes = prefixLength / 8;
        int remainder = prefixLength % 8;
        for (int i = 0; i < fullBytes; i++) {
            if (address[i] != other[i]) {
                return false;
            }
        }
        if (remainder > 0) {
            int mask = 0xFF << (8 - remainder);
            return (address[fullBytes] & mask) == (other[fullBytes] & mask);
        }
        return true;
    }

    public BigInteger startAddress() {
        return new BigInteger(1, address);
    }

    public BigInteger endAddress() {
        int hostBits = bitLength() - prefixLength;
        return startAddress().add(BigInteger.ONE.shiftLeft(hostBits)).subtract(BigInteger.ONE);
    }
}
