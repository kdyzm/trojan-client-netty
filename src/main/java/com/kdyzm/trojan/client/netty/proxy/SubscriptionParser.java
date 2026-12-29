package com.kdyzm.trojan.client.netty.proxy;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 订阅内容解析器：支持纯文本多行分享链接与 Base64（标准 / URL-safe）编码内容。
 * 单行解析失败不中断其它行，失败行进入 unsupported；节点按连接身份生成稳定 sourceKey 并去重。
 */
public final class SubscriptionParser {

    private static final String UNPARSEABLE_MESSAGE = "订阅内容无法解析";

    private final ProxyCodecRegistry registry;

    public SubscriptionParser(ProxyCodecRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("协议注册表不能为空");
        }
        this.registry = registry;
    }

    /**
     * 解析订阅内容。空内容或仅含空白/注释行返回空结果；无法解码或解码后非合法 UTF-8 时抛出 IllegalArgumentException。
     */
    public ParsedSubscription parse(String content) {
        if (content == null) {
            throw new IllegalArgumentException(UNPARSEABLE_MESSAGE);
        }
        String text = stripLeadingBom(content);
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return emptyResult();
        }
        if (trimmed.contains("://")) {
            return parseLines(text);
        }
        if (isBlankOrCommentOnly(text)) {
            //纯文本仅包含空白或 # 注释行时视为空结果，不按 Base64 解码报错
            return emptyResult();
        }
        return parseLines(stripLeadingBom(decodeBase64(text)));
    }

    private static ParsedSubscription emptyResult() {
        return new ParsedSubscription(Collections.<ProxyNode>emptyList(),
                Collections.<ParsedSubscription.UnsupportedLine>emptyList(), 0);
    }

    private static String stripLeadingBom(String content) {
        int start = 0;
        while (start < content.length() && content.charAt(start) == 0xFEFF) {
            start++;
        }
        return start == 0 ? content : content.substring(start);
    }

    private static boolean isBlankOrCommentOnly(String text) {
        String[] lines = text.split("\\r\\n|\\r|\\n", -1);
        for (String line : lines) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                return false;
            }
        }
        return true;
    }

    private ParsedSubscription parseLines(String text) {
        String[] rawLines = text.split("\\r\\n|\\r|\\n", -1);
        List<ProxyNode> nodes = new ArrayList<>();
        List<ParsedSubscription.UnsupportedLine> unsupported = new ArrayList<>();
        Map<String, Integer> canonicalOccurrences = new HashMap<>();
        Map<String, Integer> nameOccurrences = new HashMap<>();
        Set<String> usedNames = new HashSet<>();
        int totalLines = 0;
        for (int i = 0; i < rawLines.length; i++) {
            int lineNumber = i + 1;
            String line = rawLines[i].trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            totalLines++;
            String scheme = extractScheme(line);
            ProxyNode parsed;
            try {
                parsed = registry.parseLink(line, UUID.randomUUID().toString());
            } catch (RuntimeException e) {
                unsupported.add(new ParsedSubscription.UnsupportedLine(lineNumber, scheme, buildReason(e)));
                continue;
            }
            if (parsed == null) {
                unsupported.add(new ParsedSubscription.UnsupportedLine(
                        lineNumber, scheme, "不可解析（解析结果为空）"));
                continue;
            }
            String canonical = SourceKeys.canonical(parsed);
            Integer previousOccurrences = canonicalOccurrences.get(canonical);
            int occurrenceIndex = previousOccurrences == null ? 0 : previousOccurrences;
            canonicalOccurrences.put(canonical, occurrenceIndex + 1);

            String uniqueName = dedupeName(parsed.getName(), nameOccurrences, usedNames);
            ProxyNode node = parsed.toBuilder()
                    .name(uniqueName)
                    .source(NodeSource.SUBSCRIPTION)
                    .sourceKey(SourceKeys.compute(parsed, occurrenceIndex))
                    .build();
            nodes.add(node);
        }
        return new ParsedSubscription(Collections.unmodifiableList(nodes),
                Collections.unmodifiableList(unsupported), totalLines);
    }

    /**
     * 同名节点追加 " #2"、" #3"；若该名称已被其它节点占用则继续递增，保证结果中名称唯一。
     */
    private static String dedupeName(String name, Map<String, Integer> nameOccurrences, Set<String> usedNames) {
        String baseName = name == null ? "" : name;
        Integer previous = nameOccurrences.get(baseName);
        int count = previous == null ? 0 : previous;
        String candidate = count == 0 ? baseName : baseName + " #" + (count + 1);
        while (usedNames.contains(candidate)) {
            count++;
            candidate = baseName + " #" + (count + 1);
        }
        nameOccurrences.put(baseName, count + 1);
        usedNames.add(candidate);
        return candidate;
    }

    private static String extractScheme(String line) {
        int schemeIndex = line.indexOf("://");
        if (schemeIndex <= 0) {
            return "";
        }
        return line.substring(0, schemeIndex).trim().toLowerCase(Locale.ROOT);
    }

    private static String buildReason(RuntimeException e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return "不可解析";
        }
        return "不可解析（" + message.trim() + "）";
    }

    private static String decodeBase64(String content) {
        StringBuilder compactBuilder = new StringBuilder(content.length());
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            if (!Character.isWhitespace(c)) {
                compactBuilder.append(c);
            }
        }
        String compact = compactBuilder.toString();
        int padding = (4 - compact.length() % 4) % 4;
        StringBuilder paddedBuilder = new StringBuilder(compact);
        for (int i = 0; i < padding; i++) {
            paddedBuilder.append('=');
        }
        String padded = paddedBuilder.toString();
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(padded);
        } catch (IllegalArgumentException standardError) {
            try {
                decoded = Base64.getUrlDecoder().decode(padded);
            } catch (IllegalArgumentException urlSafeError) {
                throw new IllegalArgumentException(UNPARSEABLE_MESSAGE);
            }
        }
        return decodeUtf8(decoded);
    }

    private static String decodeUtf8(byte[] bytes) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException(UNPARSEABLE_MESSAGE);
        }
    }
}
