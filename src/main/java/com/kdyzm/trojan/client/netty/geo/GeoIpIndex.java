package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.routing.matcher.CidrBlock;

import java.math.BigInteger;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class GeoIpIndex {

    private final List<BigInteger[]> v4Ranges = new ArrayList<>();
    private final List<BigInteger[]> v6Ranges = new ArrayList<>();
    private final boolean reverseMatch;

    public GeoIpIndex(GeoIpEntry entry) {
        this.reverseMatch = entry.isReverseMatch();
        List<BigInteger[]> v4 = new ArrayList<>();
        List<BigInteger[]> v6 = new ArrayList<>();
        for (CidrBlock cidr : entry.getCidrs()) {
            BigInteger[] range = new BigInteger[]{cidr.startAddress(), cidr.endAddress()};
            if (cidr.bitLength() == 32) {
                v4.add(range);
            } else {
                v6.add(range);
            }
        }
        v4Ranges.addAll(merge(v4));
        v6Ranges.addAll(merge(v6));
    }

    public boolean matches(InetAddress ip) {
        byte[] address = ip.getAddress();
        List<BigInteger[]> ranges = address.length == 4 ? v4Ranges : v6Ranges;
        boolean found = contains(ranges, new BigInteger(1, address));
        return reverseMatch != found;
    }

    private static boolean contains(List<BigInteger[]> ranges, BigInteger value) {
        int low = 0;
        int high = ranges.size() - 1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            BigInteger[] range = ranges.get(mid);
            if (value.compareTo(range[0]) < 0) {
                high = mid - 1;
            } else if (value.compareTo(range[1]) > 0) {
                low = mid + 1;
            } else {
                return true;
            }
        }
        return false;
    }

    private static List<BigInteger[]> merge(List<BigInteger[]> ranges) {
        ranges.sort(Comparator.comparing((BigInteger[] range) -> range[0]));
        List<BigInteger[]> merged = new ArrayList<>();
        for (BigInteger[] range : ranges) {
            if (merged.isEmpty()) {
                merged.add(new BigInteger[]{range[0], range[1]});
                continue;
            }
            BigInteger[] last = merged.get(merged.size() - 1);
            BigInteger nextStart = last[1].add(BigInteger.ONE);
            if (range[0].compareTo(nextStart) <= 0) {
                if (range[1].compareTo(last[1]) > 0) {
                    last[1] = range[1];
                }
            } else {
                merged.add(new BigInteger[]{range[0], range[1]});
            }
        }
        return merged;
    }
}
