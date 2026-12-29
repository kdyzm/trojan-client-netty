package com.kdyzm.trojan.client.netty.proxy;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 节点协议字段校验器：校验失败统一抛出带中文说明的 IllegalArgumentException。
 */
public final class ProtocolValidator {

    private static final Pattern PORT_HOPPING_PATTERN = Pattern.compile("^\\d+-\\d+$");

    private static final Pattern PIN_SHA256_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");

    private ProtocolValidator() {
    }

    /**
     * 校验节点公共字段与协议专属字段。
     */
    public static void validate(ProxyNode node) {
        if (node == null) {
            throw new IllegalArgumentException("节点不能为空");
        }
        if (isBlank(node.getName())) {
            throw new IllegalArgumentException("节点名称不能为空");
        }
        if (isBlank(node.getServer())) {
            throw new IllegalArgumentException("节点服务器地址不能为空");
        }
        if (node.getProtocol() == null) {
            throw new IllegalArgumentException("节点协议不能为空");
        }
        if (node.getPort() < 1 || node.getPort() > 65535) {
            throw new IllegalArgumentException("节点端口必须在 1-65535 范围内，实际为: " + node.getPort());
        }
        switch (node.getProtocol()) {
            case VLESS:
                validateVless(node);
                break;
            case HYSTERIA2:
                validateHysteria2(node);
                break;
            case TROJAN:
                validateTrojan(node);
                break;
            default:
                throw new IllegalArgumentException("不支持的节点协议: " + node.getProtocol());
        }
    }

    private static void validateVless(ProxyNode node) {
        if (isBlank(node.getUuid())) {
            throw new IllegalArgumentException("VLESS 节点 uuid 不能为空");
        }
        String transport = normalize(node.getTransport());
        if (!isBlank(transport) && !"tcp".equals(transport) && !"ws".equals(transport)) {
            throw new IllegalArgumentException("VLESS 节点 transport 仅支持 tcp/ws，实际为: " + node.getTransport());
        }
        String security = normalize(node.getSecurity());
        if (!isBlank(security) && !"tls".equals(security) && !"reality".equals(security) && !"none".equals(security)) {
            throw new IllegalArgumentException("VLESS 节点 security 仅支持 tls/reality/none，实际为: " + node.getSecurity());
        }
        String flow = normalize(node.getFlow());
        if (!isBlank(flow) && !"xtls-rprx-vision".equals(flow)) {
            throw new IllegalArgumentException("VLESS 节点 flow 仅支持 xtls-rprx-vision，实际为: " + node.getFlow());
        }
        if (!isBlank(flow) && !"tls".equals(security) && !"reality".equals(security)) {
            throw new IllegalArgumentException("VLESS 节点启用 flow 时 security 必须为 tls 或 reality，实际为: "
                    + node.getSecurity());
        }
        if ("reality".equals(security)) {
            if (isBlank(node.getPublicKey())) {
                throw new IllegalArgumentException("VLESS Reality 节点 publicKey 不能为空");
            }
            if (isBlank(node.getSni())) {
                throw new IllegalArgumentException("VLESS Reality 节点 sni 不能为空");
            }
        }
    }

    private static void validateHysteria2(ProxyNode node) {
        if (isBlank(node.getPassword())) {
            throw new IllegalArgumentException("Hysteria2 节点 password 不能为空");
        }
        String portHopping = node.getPortHopping();
        if (!isBlank(portHopping)) {
            String trimmed = portHopping.trim();
            if (!PORT_HOPPING_PATTERN.matcher(trimmed).matches()) {
                throw new IllegalArgumentException("Hysteria2 节点 portHopping 格式必须为 起始端口-结束端口，实际为: " + portHopping);
            }
            String[] parts = trimmed.split("-");
            long start;
            long end;
            try {
                start = Long.parseLong(parts[0]);
                end = Long.parseLong(parts[1]);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Hysteria2 节点 portHopping 端口数值无效: " + portHopping);
            }
            if (start > end) {
                throw new IllegalArgumentException("Hysteria2 节点 portHopping 起始端口不能大于结束端口: " + portHopping);
            }
            if (start < 1 || start > 65535 || end < 1 || end > 65535) {
                throw new IllegalArgumentException("Hysteria2 节点 portHopping 端口必须在 1-65535 范围内: " + portHopping);
            }
        }
        if (!isBlank(node.getPinSha256())) {
            String pin = node.getPinSha256().trim();
            if (!PIN_SHA256_PATTERN.matcher(pin).matches()) {
                throw new IllegalArgumentException("Hysteria2 节点 pinSHA256 必须为 64 位十六进制字符串");
            }
        }
        if (node.getUpMbps() != null && node.getUpMbps() < 0) {
            throw new IllegalArgumentException("Hysteria2 节点 upMbps 不能为负数");
        }
        if (node.getDownMbps() != null && node.getDownMbps() < 0) {
            throw new IllegalArgumentException("Hysteria2 节点 downMbps 不能为负数");
        }
        if (!isBlank(node.getObfsType()) && isBlank(node.getObfsPassword())) {
            throw new IllegalArgumentException("Hysteria2 节点启用 obfs 时 obfsPassword 不能为空");
        }
    }

    private static void validateTrojan(ProxyNode node) {
        if (isBlank(node.getPassword())) {
            throw new IllegalArgumentException("Trojan 节点 password 不能为空");
        }
    }

    private static String normalize(String value) {
        return value == null ? null : value.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
