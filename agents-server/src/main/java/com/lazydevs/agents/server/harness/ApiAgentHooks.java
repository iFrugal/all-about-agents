package com.lazydevs.agents.server.harness;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.runtime.api.ApiAgentHook;
import com.lazydevs.agents.runtime.api.ApiAgentSpec;

/** Every {@link ApiAgentHook} bean, by name. An agent runs only the hooks it names, in its order. */
@Service
public class ApiAgentHooks {

    private final Map<String, ApiAgentHook> byName = new LinkedHashMap<>();
    private final int maxHookCallsLimit;

    public ApiAgentHooks(List<ApiAgentHook> hooks) {
        this(hooks, 20);
    }

    /** @param maxHookCallsLimit the most model calls an agent may let its hooks make per request ({@code agents.api.max-hook-calls}) */
    @org.springframework.beans.factory.annotation.Autowired
    public ApiAgentHooks(List<ApiAgentHook> hooks, @Value("${agents.api.max-hook-calls:20}") int maxHookCallsLimit) {
        this.maxHookCallsLimit = maxHookCallsLimit;
        for (ApiAgentHook h : hooks) {
            if (h.name() == null || !h.name().matches("[a-z][a-z0-9-]{0,60}")) {
                throw new IllegalStateException("hook name '" + h.name() + "' must be lowercase letters, digits and '-'");
            }
            if (byName.putIfAbsent(h.name(), h) != null) throw new IllegalStateException("two hooks are named " + h.name());
        }
    }

    public Set<String> names() {
        return byName.keySet();
    }

    /** The hooks the agent names. One that no longer exists is an error, so a check is never silently skipped. */
    public List<ApiAgentHook> forAgent(ApiAgentSpec spec) {
        List<ApiAgentHook> out = new ArrayList<>();
        for (String n : spec.hooks()) {
            ApiAgentHook h = byName.get(n);
            if (h == null) throw new IllegalStateException("agent " + spec.name() + " names hook '" + n + "', which this server does not have");
            out.add(h);
        }
        return out;
    }

    public int maxHookCallsLimit() {
        return maxHookCallsLimit;
    }

    void check(ApiAgentSpec spec) {
        if (spec.maxHookCalls() != null && spec.maxHookCalls() > maxHookCallsLimit) {
            throw new IllegalArgumentException("maxHookCalls can be at most " + maxHookCallsLimit + " on this server (agents.api.max-hook-calls)");
        }
        for (String n : spec.hooks()) {
            if (!byName.containsKey(n)) throw new IllegalArgumentException("unknown hook '" + n + "'; this server has " + byName.keySet());
        }
    }
}
