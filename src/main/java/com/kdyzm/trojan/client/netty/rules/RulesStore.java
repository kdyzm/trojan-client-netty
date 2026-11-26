package com.kdyzm.trojan.client.netty.rules;

import com.kdyzm.trojan.client.netty.routing.RoutingDecision;
import com.kdyzm.trojan.client.netty.routing.RoutingRule;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import com.kdyzm.trojan.client.netty.routing.RuleParser;
import lombok.extern.slf4j.Slf4j;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
public class RulesStore {

    private static final String HEADER = "# 由 trojan-client 生成，请通过 /config 页面编辑";

    private final File rulesFile;
    private final File pacFile;
    private final RoutingSettings bootstrapSettings;
    private final RoutingRegistry registry;

    private long loadedMtime = -1L;
    private int version = 0;
    private RulesState state;

    public RulesStore(File rulesFile, File pacFile, RoutingSettings bootstrapSettings,
                      RoutingRegistry registry) {
        this.rulesFile = rulesFile;
        this.pacFile = pacFile;
        this.bootstrapSettings = bootstrapSettings;
        this.registry = registry;
        this.state = new RulesState(Collections.<RoutingRule>emptyList(), bootstrapSettings, 0,
                System.currentTimeMillis(), null);
    }

    public synchronized void initialize() throws IOException {
        if (!rulesFile.exists()) {
            String initialText = pacFile != null && pacFile.exists() ? migratePac() : defaultRulesText();
            writeAtomically(initialText);
        }
        loadAndPublish(readText(), true);
        loadedMtime = rulesFile.lastModified();
    }

    public synchronized RulesState state() {
        return state;
    }

    public synchronized RoutingSettings currentSettings() {
        return state.getSettings();
    }

    public synchronized String currentRuleLines() {
        StringBuilder sb = new StringBuilder();
        for (RoutingRule rule : state.getRules()) {
            sb.append(rule.toLine()).append(System.lineSeparator());
        }
        return sb.toString();
    }

    public synchronized void save(String ruleText, RoutingSettings settings) throws IOException {
        List<RoutingRule> rules = RuleParser.parseAll(ruleText);
        String text = dump(settings, rules);
        writeAtomically(text);
        publish(rules, settings, null);
        loadedMtime = rulesFile.lastModified();
    }

    public synchronized boolean reloadIfChanged() {
        if (rulesFile == null || !rulesFile.exists()) {
            return false;
        }
        long mtime = rulesFile.lastModified();
        if (mtime == loadedMtime) {
            return false;
        }
        try {
            loadAndPublish(readText(), false);
            loadedMtime = mtime;
            return true;
        } catch (Exception e) {
            log.warn("rules.yml 外部修改加载失败，保留上一版规则: {}", e.getMessage());
            state = new RulesState(state.getRules(), state.getSettings(), state.getVersion(),
                    state.getLoadedAtMillis(), e.getMessage());
            loadedMtime = mtime;
            return false;
        }
    }

    private void loadAndPublish(String text, boolean failFast) throws IOException {
        try {
            Map<String, Object> root = new Yaml().load(text);
            RoutingSettings settings = settingsFrom(root);
            List<RoutingRule> rules = rulesFrom(root);
            publish(rules, settings, null);
        } catch (RuntimeException e) {
            if (failFast) {
                throw new IOException("rules.yml 解析失败: " + e.getMessage(), e);
            }
            throw e;
        }
    }

    private RoutingSettings settingsFrom(Map<String, Object> root) {
        if (root == null) {
            return bootstrapSettings;
        }
        String mode = stringValue(root.get("mode"));
        String finalValue = stringValue(root.get("final"));
        String strategy = stringValue(root.get("domainStrategy"));
        return RoutingSettings.parse(mode, finalValue, strategy, bootstrapSettings);
    }

    private List<RoutingRule> rulesFrom(Map<String, Object> root) {
        if (root == null) {
            throw new IllegalArgumentException("rules.yml 缺少 rules 列表");
        }
        Object raw = root.get("rules");
        if (raw == null) {
            throw new IllegalArgumentException("rules.yml 缺少 rules 列表");
        }
        if (!(raw instanceof List)) {
            throw new IllegalArgumentException("rules 必须是字符串列表");
        }
        List<String> lines = new ArrayList<>();
        for (Object item : (List<?>) raw) {
            if (!(item instanceof String)) {
                throw new IllegalArgumentException("rules 每项必须是字符串");
            }
            lines.add((String) item);
        }
        return RuleParser.parseAll(String.join(System.lineSeparator(), lines));
    }

    private void publish(List<RoutingRule> rules, RoutingSettings settings, String error) {
        registry.rebuildRules(rules, settings);
        version++;
        state = new RulesState(Collections.unmodifiableList(new ArrayList<>(rules)), settings,
                version, System.currentTimeMillis(), error);
    }

    private String readText() throws IOException {
        return new String(Files.readAllBytes(rulesFile.toPath()), StandardCharsets.UTF_8);
    }

    private String defaultRulesText() {
        return dump(bootstrapSettings, Collections.<RoutingRule>emptyList());
    }

    private String dump(RoutingSettings settings, List<RoutingRule> rules) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("mode", settings.getMode().wireName());
        root.put("final", settings.getFinalDecision() == RoutingDecision.PROXY ? "proxy" : "direct");
        root.put("domainStrategy", settings.getDomainStrategy().wireName());
        List<String> lines = new ArrayList<>();
        for (RoutingRule rule : rules) {
            lines.add(rule.toLine());
        }
        root.put("rules", lines);
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setPrettyFlow(true);
        String body = new Yaml(options).dump(root);
        return HEADER + System.lineSeparator() + body;
    }

    private String migratePac() throws IOException {
        List<String[]> entries = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(pacFile.toPath(), StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int colon = trimmed.lastIndexOf(':');
                if (colon <= 0) {
                    log.warn("忽略无法迁移的 pac 行: {}", trimmed);
                    continue;
                }
                String domain = trimmed.substring(0, colon).trim().toLowerCase();
                String modeText = trimmed.substring(colon + 1).trim();
                if (domain.isEmpty() || domain.replace(".", "").isEmpty()) {
                    //域名归一化会去掉首尾点，全是点（如 "." / ".."）的行迁移后为空规则，跳过而不中断迁移
                    log.warn("忽略规范化后为空的 pac 域名: {}", trimmed);
                    continue;
                }
                entries.add(new String[]{domain, modeText});
            }
        }
        entries.sort(Comparator.comparingInt((String[] item) -> item[0].length()).reversed());
        List<String> lines = new ArrayList<>();
        for (String[] entry : entries) {
            RoutingDecision action;
            if ("1".equals(entry[1])) {
                action = RoutingDecision.PROXY;
            } else if ("-1".equals(entry[1])) {
                action = RoutingDecision.BLOCK;
            } else if ("0".equals(entry[1])) {
                action = RoutingDecision.DIRECT;
            } else {
                log.warn("忽略未知 pac 模式值: {}:{}", entry[0], entry[1]);
                continue;
            }
            lines.add("DOMAIN-SUFFIX," + entry[0] + "," + action.name());
        }
        log.info("已从 pac.txt 迁移 {} 条规则到 rules.yml", lines.size());
        return dump(bootstrapSettings, RuleParser.parseAll(String.join(System.lineSeparator(), lines)));
    }

    private void writeAtomically(String text) throws IOException {
        Path target = rulesFile.toPath().toAbsolutePath();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = parent == null
                ? Files.createTempFile("rules", ".tmp")
                : Files.createTempFile(parent, "rules", ".tmp");
        Files.write(temp, text.getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
