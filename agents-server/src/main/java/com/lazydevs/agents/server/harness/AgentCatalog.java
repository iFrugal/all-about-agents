package com.lazydevs.agents.server.harness;

import com.lazydevs.agents.api.agent.AgentDefinition;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.AgentStore;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.lazydevs.agents.eval.json.Json;

/** Versioned agent definitions per tenant. Versions are immutable: saving the same name and version twice is refused. */
@Service
public class AgentCatalog {

    public record Saved(String name, String version, String kind) {}

    private final AgentStore store;
    private final PlatformAudit audit;
    private final PlatformTools platformTools;

    public AgentCatalog(AgentStore store, PlatformAudit audit, PlatformTools platformTools) {
        this.store = store;
        this.audit = audit;
        this.platformTools = platformTools;
    }

    public Saved save(String tenant, String actor, AgentDefinition def) {
        def.validate(platformTools.forTenant(tenant).keySet());
        store.insert(tenant, actor, def);
        audit.record(tenant, actor, "agent.save", def.name() + "@" + def.version(), Json.object().put("kind", def.kind()));
        return new Saved(def.name(), def.version(), def.kind());
    }

    public Optional<AgentDefinition> find(String tenant, String name, String version) {
        return store.find(tenant, name, version);
    }

    public AgentDefinition require(String tenant, String name, String version, String kind) {
        AgentDefinition def = find(tenant, name, version).orElseThrow(() -> new IllegalArgumentException("no agent " + name));
        if (kind != null && !kind.equals(def.kind())) {
            throw new IllegalArgumentException(name + " is not " + (AgentDefinition.API.equals(kind) ? "an API-mode" : "an agentic") + " agent");
        }
        return def;
    }

    public List<AgentStore.AgentRow> list(String tenant) {
        return store.list(tenant);
    }
}
