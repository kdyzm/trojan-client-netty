package com.kdyzm.trojan.client.netty.routing;

import java.util.ArrayList;
import java.util.List;

public final class RuleCompiler {

    private RuleCompiler() {
    }

    public static List<CompiledRule> compile(List<RoutingRule> rules) {
        List<CompiledRule> compiled = new ArrayList<>(rules.size());
        for (RoutingRule rule : rules) {
            compiled.add(CompiledRule.compile(rule));
        }
        return compiled;
    }
}
