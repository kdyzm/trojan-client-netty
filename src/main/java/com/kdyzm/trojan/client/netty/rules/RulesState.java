package com.kdyzm.trojan.client.netty.rules;

import com.kdyzm.trojan.client.netty.routing.RoutingRule;
import com.kdyzm.trojan.client.netty.routing.RoutingSettings;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

@Getter
@AllArgsConstructor
public class RulesState {

    private final List<RoutingRule> rules;
    private final RoutingSettings settings;
    private final int version;
    private final long loadedAtMillis;
    private final String error;
}
