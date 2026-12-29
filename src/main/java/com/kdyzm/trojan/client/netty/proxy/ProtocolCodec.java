package com.kdyzm.trojan.client.netty.proxy;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 协议编解码策略：解析各协议分享链接并转换为 sing-box 出站配置。
 */
public interface ProtocolCodec {

    /**
     * 该 codec 对应的协议类型。
     */
    ProtocolType protocol();

    /**
     * 解析分享链接，生成来源为 MANUAL 的节点。
     *
     * @param link 分享链接
     * @param id   节点 id（由调用方生成或指定）
     */
    ProxyNode parseLink(String link, String id);

    /**
     * 将节点转换为 sing-box outbounds 数组中的单个出站对象。
     */
    Map<String, Object> toSingBoxOutbound(ProxyNode node);
}

/**
 * 分享链接解析公共辅助方法（仅同包 codec 使用）。
 */
final class LinkSupport {

    private static final String MISSING_SCHEME_MESSAGE = "不支持的协议: 缺少 scheme";

    private LinkSupport() {
    }

    static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    static String blankToNull(String value) {
        return isBlank(value) ? null : value;
    }

    static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static String normalizeLower(String value) {
        String trimmed = trimToNull(value);
        return trimmed == null ? null : trimmed.toLowerCase(Locale.ROOT);
    }

    /**
     * URL 百分号解码（UTF-8），'+' 保持字面值不转为空格。
     */
    static String percentDecode(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        try {
            // URLDecoder 会把 '+' 当作空格，先替换为 %2B 以保留字面 '+'
            return URLDecoder.decode(value.replace("+", "%2B"), "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("当前 JVM 不支持 UTF-8", e);
        } catch (IllegalArgumentException e) {
            // 不透出 URLDecoder 的英文异常消息与原始值，避免把凭据等内容带到日志
            throw new IllegalArgumentException("分享链接 URL 编码无效", e);
        }
    }

    /**
     * 提取并小写化分享链接的 scheme；缺少 scheme 视为不支持的协议。
     */
    static String extractScheme(String link) {
        if (link == null) {
            throw new IllegalArgumentException("分享链接不能为空");
        }
        String text = link.trim();
        int idx = text.indexOf("://");
        if (idx <= 0) {
            throw new IllegalArgumentException(MISSING_SCHEME_MESSAGE);
        }
        return text.substring(0, idx).toLowerCase(Locale.ROOT);
    }

    /**
     * 校验链接 scheme 是否属于指定 codec 支持的 scheme，错误消息不包含输入内容。
     */
    static void requireScheme(String scheme, String... supportedSchemes) {
        for (String supported : supportedSchemes) {
            if (supported.equals(scheme)) {
                return;
            }
        }
        throw new IllegalArgumentException("不支持的协议: " + scheme);
    }

    /**
     * 手写拆分分享链接公共结构：scheme://userinfo@host:port?query#fragment。
     * 不依赖 java.net.URI，避免对未编码字符的严格校验。
     */
    static ParsedLink splitLink(String link) {
        if (link == null) {
            throw new IllegalArgumentException("分享链接不能为空");
        }
        String text = link.trim();
        int schemeIdx = text.indexOf("://");
        if (schemeIdx <= 0) {
            throw new IllegalArgumentException(MISSING_SCHEME_MESSAGE);
        }
        String scheme = text.substring(0, schemeIdx).toLowerCase(Locale.ROOT);
        String rest = text.substring(schemeIdx + 3);

        // 先切 fragment，再切 query，避免名称中的 '?' 干扰 query 解析
        String fragment = "";
        int hashIdx = rest.indexOf('#');
        if (hashIdx >= 0) {
            fragment = rest.substring(hashIdx + 1);
            rest = rest.substring(0, hashIdx);
        }

        String queryText = "";
        int queryIdx = rest.indexOf('?');
        if (queryIdx >= 0) {
            queryText = rest.substring(queryIdx + 1);
            rest = rest.substring(0, queryIdx);
        }

        // 容忍端口后多写一个斜杠的链接（如 host:443/?type=ws）
        int slashIdx = rest.indexOf('/');
        if (slashIdx >= 0) {
            String tail = rest.substring(slashIdx);
            if (!isOnlySlashes(tail)) {
                throw new IllegalArgumentException("分享链接格式无效: 主机部分包含路径");
            }
            rest = rest.substring(0, slashIdx);
        }

        int atIdx = rest.lastIndexOf('@');
        if (atIdx < 0) {
            throw new IllegalArgumentException("分享链接格式无效: 缺少用户信息");
        }
        String credential = percentDecode(rest.substring(0, atIdx));
        String hostPort = rest.substring(atIdx + 1);
        if (hostPort.isEmpty()) {
            throw new IllegalArgumentException("分享链接格式无效: 缺少服务器地址");
        }

        String host;
        String portText;
        if (hostPort.charAt(0) == '[') {
            int closeIdx = hostPort.indexOf(']');
            if (closeIdx < 0) {
                throw new IllegalArgumentException("分享链接格式无效: IPv6 地址缺少 ']'");
            }
            host = hostPort.substring(1, closeIdx);
            String after = hostPort.substring(closeIdx + 1);
            if (!after.startsWith(":")) {
                throw new IllegalArgumentException("分享链接缺少端口");
            }
            portText = after.substring(1);
        } else {
            int colonIdx = hostPort.lastIndexOf(':');
            if (colonIdx < 0) {
                throw new IllegalArgumentException("分享链接缺少端口");
            }
            host = hostPort.substring(0, colonIdx);
            portText = hostPort.substring(colonIdx + 1);
        }
        if (isBlank(host)) {
            throw new IllegalArgumentException("分享链接格式无效: 缺少服务器地址");
        }
        int port = parsePort(portText);

        Map<String, String> query = parseQuery(queryText);
        String decodedName = percentDecode(fragment);
        String fallbackName = host + ":" + port;
        String name = isBlank(decodedName) ? fallbackName : decodedName;

        return new ParsedLink(scheme, credential, host, port, query, name);
    }

    private static boolean isOnlySlashes(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) != '/') {
                return false;
            }
        }
        return !value.isEmpty();
    }

    static int parsePort(String portText) {
        if (portText == null || portText.isEmpty()) {
            throw new IllegalArgumentException("分享链接缺少端口");
        }
        for (int i = 0; i < portText.length(); i++) {
            char c = portText.charAt(i);
            if (c < '0' || c > '9') {
                throw new IllegalArgumentException("端口无效: " + portText);
            }
        }
        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("端口无效: " + portText);
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("端口无效: " + portText);
        }
        return port;
    }

    static Map<String, String> parseQuery(String queryText) {
        Map<String, String> params = new LinkedHashMap<>();
        if (queryText == null || queryText.isEmpty()) {
            return params;
        }
        String[] pairs = queryText.split("&", -1);
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                continue;
            }
            int eqIdx = pair.indexOf('=');
            String rawKey = eqIdx >= 0 ? pair.substring(0, eqIdx) : pair;
            String rawValue = eqIdx >= 0 ? pair.substring(eqIdx + 1) : "";
            String key = percentDecode(rawKey);
            if (key.isEmpty()) {
                continue;
            }
            // 重复 key 以最后一个值为准
            params.put(key, percentDecode(rawValue));
        }
        return params;
    }

    /**
     * 白名单外且值非空的参数一律拒绝，避免静默丢弃影响连接语义的参数。
     */
    static void rejectUnknownParams(Map<String, String> params, Set<String> allowedKeys) {
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (!allowedKeys.contains(entry.getKey()) && !isBlank(entry.getValue())) {
                throw new IllegalArgumentException("不支持参数: " + entry.getKey());
            }
        }
    }

    static boolean parseBoolean(String key, String value) {
        String normalized = normalizeLower(value);
        if (normalized == null) {
            return false;
        }
        if ("true".equals(normalized) || "1".equals(normalized)) {
            return true;
        }
        if ("false".equals(normalized) || "0".equals(normalized)) {
            return false;
        }
        throw new IllegalArgumentException("不支持的参数值: " + key + "=" + value);
    }

    static Integer parseNonNegativeInt(String key, String value) {
        String normalized = normalizeLower(value);
        if (normalized == null) {
            return null;
        }
        int number;
        try {
            number = Integer.parseInt(normalized);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("不支持的参数值: " + key + "=" + value);
        }
        if (number < 0) {
            throw new IllegalArgumentException("不支持的参数值: " + key + "=" + value);
        }
        return number;
    }

    static String requireCredential(String value, String protocolLabel, String credentialName) {
        if (isBlank(value)) {
            throw new IllegalArgumentException(protocolLabel + " 分享链接缺少" + credentialName);
        }
        return value;
    }

    /**
     * 将逗号分隔的 alpn 参数规范化为去空白、过滤空项后的逗号分隔字符串；无有效项返回 null。
     */
    static String parseAlpn(String value) {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        for (String part : trimmed.split(",")) {
            String item = part.trim();
            if (item.isEmpty()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append(',');
            }
            builder.append(item);
        }
        return builder.length() == 0 ? null : builder.toString();
    }

    /**
     * 将规范化后的 alpn 字符串拆为 sing-box 所需的 List&lt;String&gt;；为空返回空列表。
     */
    static List<String> alpnToList(String value) {
        String normalized = parseAlpn(value);
        if (normalized == null) {
            return Collections.emptyList();
        }
        return Arrays.asList(normalized.split(","));
    }

    /**
     * 解析后的链接公共部分。
     */
    static final class ParsedLink {

        final String scheme;
        final String credential;
        final String host;
        final int port;
        final Map<String, String> query;
        final String name;

        ParsedLink(String scheme, String credential, String host, int port,
                   Map<String, String> query, String name) {
            this.scheme = scheme;
            this.credential = credential;
            this.host = host;
            this.port = port;
            this.query = query;
            this.name = name;
        }
    }
}
