package com.lazydevs.agents.server.harness;

import com.lazydevs.agents.api.agent.AgentDefinition;

import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.AgentStore;
import com.lazydevs.agents.api.store.ReleaseStore;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.lazydevs.agents.eval.json.Json;

/** Versioned agent definitions per tenant. Versions are immutable: saving the same name and version twice is refused. */
@Service
public class AgentCatalog {

    public record Saved(String name, String version, String kind) {}

    private final AgentStore store;
    private final ReleaseStore releases;
    private final PlatformAudit audit;
    private final PlatformTools platformTools;
    private final boolean publishRequired;
    private final ApiAgentHooks hooks;

    public AgentCatalog(AgentStore store, ReleaseStore releases, PlatformAudit audit, PlatformTools platformTools, ApiAgentHooks hooks,
                        @Value("${agents.publish.required:false}") boolean publishRequired) {
        this.hooks = hooks;
        this.store = store;
        this.releases = releases;
        this.audit = audit;
        this.platformTools = platformTools;
        this.publishRequired = publishRequired;
    }

    public Saved save(String tenant, String actor, AgentDefinition def) {
        def.validate(platformTools.forTenant(tenant).keySet());
        if (AgentDefinition.API.equals(def.kind())) hooks.check(def.api());
        store.insert(tenant, actor, def);
        audit.record(tenant, actor, "agent.save", def.name() + "@" + def.version(), Json.object().put("kind", def.kind()));
        return new Saved(def.name(), def.version(), def.kind());
    }

    public Optional<AgentDefinition> find(String tenant, String name, String version) {
        return store.find(tenant, name, version);
    }

    /**
     * The version a caller gets: the one it names, else the live (published) version, else, unless
     * {@code agents.publish.required} is set, the newest saved one.
     */
    public Optional<AgentDefinition> callable(String tenant, String name, String version) {
        if (version != null) return find(tenant, name, version);
        var live = releases.live(tenant, name);
        if (live.isPresent()) return find(tenant, name, live.get().version());
        if (publishRequired) {
            if (find(tenant, name, null).isPresent()) {
                throw new IllegalArgumentException("agent " + name + " has no published version yet; publish one, or name a version");
            }
            return Optional.empty();
        }
        return find(tenant, name, null);
    }

    public AgentDefinition require(String tenant, String name, String version, String kind) {
        AgentDefinition def = callable(tenant, name, version).orElseThrow(() -> new IllegalArgumentException("no agent " + name));
        if (kind != null && !kind.equals(def.kind())) {
            throw new IllegalArgumentException(name + " is not " + (AgentDefinition.API.equals(kind) ? "an API-mode" : "an agentic") + " agent");
        }
        return def;
    }

    public List<AgentStore.AgentRow> list(String tenant) {
        return store.list(tenant);
    }
}
