package com.kdyzm.trojan.client.netty.properties;

import com.kdyzm.trojan.client.netty.factory.YamlPropertySourceFactory;
import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.context.annotation.PropertySource;
import org.springframework.stereotype.Component;

/**
 * @author kdyzm
 * @date 2021-04-24
 */
@Data
@Component
@PropertySource(value = {"file:${trojan.data.dir:data}/config.yml"}, factory = YamlPropertySourceFactory.class)
public class ConfigProperties {

    /**
     * 运行模式
     * <ul>
     *     <li>global：全局代理模式</li>
     *     <li>pac：白名单模式</li>
     *     <li>direct：直连模式</li>
     * </ul>
     */
    @Value("${proxy.mode}")
    private String proxyMode;

    /**
     * pac文件的路径
     */
    @Value("${pacfile.path}")
    private String pacFilePath;

    /**
     * 是否认证的开关
     */
    @Value("${socks5.authentication.enabel}")
    private boolean authentication;

    /**
     * http 代理端口的认证开关（Proxy-Authorization Basic，凭据复用 users.properties）。
     * 默认关闭；如需开启请在 config.yml 添加 http.authentication.enabel: true（拼写沿用 socks5 的既有写法）
     */
    @Value("${http.authentication.enabel:false}")
    private boolean httpAuthentication;

    /**
     * 服务绑定的端口号
     */
    @Value("${server.port.socks5}")
    private Integer socks5Port;

    @Value("${server.port.http}")
    private Integer httpPort;

    /**
     * 认证文件路径
     */
    @Value("${socks5.authentication.path}")
    private String authenticationPath;

    /**
     * trojan服务器地址
     */
    @Value("${trojan.server.host}")
    private String trojanServerHost;

    /**
     * trojan服务器端口号
     */
    @Value("${trojan.server.port}")
    private int trojanServerPort;

    /**
     * trojan密码
     */
    @Value("${trojan.password}")
    private String trojanPassword;

    /**
     * 监控端口监听开关（默认开启；config.yml 可配 monitor.enabled: false 关闭）
     */
    @Value("${monitor.enabled:true}")
    private boolean monitorEnabled;

    /**
     * 监控端口绑定地址（默认 127.0.0.1 仅本机；目标地址列表属敏感信息，如需局域网访问改为 0.0.0.0）
     */
    @Value("${monitor.host:127.0.0.1}")
    private String monitorHost;

    /**
     * 监控端口号（默认 10810；冲突时仅告警停用监控，不影响代理主服务）
     */
    @Value("${monitor.port:10810}")
    private int monitorPort;

    @Value("${geo.geoip.path:./geoip.dat}")
    private String geoipPath;

    @Value("${geo.geosite.path:./geosite.dat}")
    private String geositePath;

    @Value("${geo.geoip.url:https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat}")
    private String geoipUrl;

    @Value("${geo.geosite.url:https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat}")
    private String geositeUrl;

    @Value("${geo.update.intervalHours:24}")
    private int geoUpdateIntervalHours;

    @Value("${geo.download.timeoutMillis:60000}")
    private int geoDownloadTimeoutMillis;

    @Value("${rules.path:./rules.yml}")
    private String rulesPath;

    @Value("${dns.servers:}")
    private String dnsServers;

    @Value("${dns.timeoutMillis:3000}")
    private long dnsTimeoutMillis;

    @Value("${dns.cacheTtlSeconds:300}")
    private int dnsCacheTtlSeconds;

    @Value("${dns.resolveIpv6:false}")
    private boolean dnsResolveIpv6;

    @Value("${routing.mode:}")
    private String routingMode;

    @Value("${routing.final:}")
    private String routingFinal;

    @Value("${routing.domainStrategy:}")
    private String routingDomainStrategy;

    /**
     * 解析 dns.servers 为地址列表；空字符串表示使用系统 DNS。
     * 支持 host、host:port、[ipv6]:port 三种写法，默认端口 53。
     */
    public java.util.List<java.net.InetSocketAddress> getDnsServerAddresses() {
        java.util.List<java.net.InetSocketAddress> result = new java.util.ArrayList<>();
        if (dnsServers == null || dnsServers.trim().isEmpty()) {
            return result;
        }
        for (String item : dnsServers.split(",")) {
            String value = item.trim();
            if (value.isEmpty()) {
                continue;
            }
            String host = value;
            int port = 53;
            if (value.startsWith("[")) {
                int close = value.indexOf(']');
                if (close > 0) {
                    host = value.substring(1, close);
                    if (value.length() > close + 2 && value.charAt(close + 1) == ':') {
                        port = Integer.parseInt(value.substring(close + 2));
                    }
                }
            } else {
                int colon = value.lastIndexOf(':');
                if (colon > 0 && colon < value.length() - 1) {
                    host = value.substring(0, colon);
                    port = Integer.parseInt(value.substring(colon + 1));
                }
            }
            result.add(new java.net.InetSocketAddress(host, port));
        }
        return result;
    }
}
