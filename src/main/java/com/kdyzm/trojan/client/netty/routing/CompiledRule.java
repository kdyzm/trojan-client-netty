package com.kdyzm.trojan.client.netty.routing;

import com.kdyzm.trojan.client.netty.geo.GeoData;
import com.kdyzm.trojan.client.netty.routing.matcher.CidrBlock;
import com.kdyzm.trojan.client.netty.routing.matcher.DomainMatcher;
import lombok.Getter;

import java.net.InetAddress;
import java.util.regex.Pattern;

@Getter
public final class CompiledRule {

    private final RuleType type;
    private final String value;
    private final RoutingDecision action;
    private final Pattern pattern;
    private final CidrBlock cidr;

    private CompiledRule(RuleType type, String value, RoutingDecision action,
                         Pattern pattern, CidrBlock cidr) {
        this.type = type;
        this.value = value;
        this.action = action;
        this.pattern = pattern;
        this.cidr = cidr;
    }

    public static CompiledRule compile(RoutingRule rule) {
        Pattern pattern = null;
        CidrBlock cidr = null;
        if (rule.getType() == RuleType.DOMAIN_REGEX) {
            pattern = Pattern.compile(rule.getValue(), Pattern.CASE_INSENSITIVE);
        } else if (rule.getType() == RuleType.IP_CIDR || rule.getType() == RuleType.IP_CIDR6) {
            cidr = CidrBlock.parse(rule.getValue());
        }
        return new CompiledRule(rule.getType(), rule.getValue(), rule.getAction(), pattern, cidr);
    }

    public boolean matchesDomain(String host, GeoData geoData) {
        switch (type) {
            case DOMAIN:
                return DomainMatcher.exact(host, value);
            case DOMAIN_SUFFIX:
                return DomainMatcher.suffix(host, value);
            case DOMAIN_KEYWORD:
                return DomainMatcher.keyword(host, value);
            case DOMAIN_REGEX:
                return pattern.matcher(DomainMatcher.normalize(host)).matches();
            case GEOSITE:
                return geoData.matchSite(value, host);
            default:
                return false;
        }
    }

    public boolean matchesIp(InetAddress ip, GeoData geoData) {
        switch (type) {
            case IP_CIDR:
            case IP_CIDR6:
                return cidr.contains(ip);
            case GEOIP:
                return geoData.matchIp(value, ip);
            default:
                return false;
        }
    }
}
