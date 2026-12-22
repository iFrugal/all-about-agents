package com.lazydevs.agents.server.harness;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.tool.ToolProvider;
import com.lazydevs.agents.eval.security.Tool;
import com.lazydevs.agents.runtime.kb.KbTool;

/** Every {@link ToolProvider} bean's tools for a tenant, by name. */
@Service
public class PlatformTools {

    private final List<ToolProvider> providers;

    public PlatformTools(List<ToolProvider> providers) {
        this.providers = List.copyOf(providers);
    }

    public Map<String, Tool> forTenant(String tenant) {
        Map<String, Tool> out = new LinkedHashMap<>();
        for (ToolProvider p : providers) {
            for (Tool t : p.tools(tenant)) {
                if (KbTool.NAME.equals(t.name()) || out.putIfAbsent(t.name(), t) != null) {
                    throw new IllegalStateException("two platform tools are named " + t.name());
                }
            }
        }
        return out;
    }
}
