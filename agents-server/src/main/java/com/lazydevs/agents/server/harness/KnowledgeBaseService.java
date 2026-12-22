package com.lazydevs.agents.server.harness;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;

import com.lazydevs.agents.server.harness.kb.KbIndexFactory;
import com.lazydevs.agents.server.harness.kb.KbSourceFactory;
import com.lazydevs.agents.server.harness.store.KnowledgeBaseStore;
import com.lazydevs.agents.server.harness.store.KnowledgeBaseStore.KbRecord;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.runtime.kb.KbIndex;
import tools.jackson.databind.JsonNode;

/**
 * Knowledge bases per tenant: the definition (source type, options, access groups) is stored; the index is built
 * by the {@link KbIndexFactory} and kept per node, rebuilt from the source on first use after a restart.
 */
@Service
public class KnowledgeBaseService {

    public record KbSaved(String name, int documents, int chunks) {}

    private final KnowledgeBaseStore store;
    private final Map<String, KbSourceFactory> sources = new LinkedHashMap<>();
    private final KbIndexFactory indexes;
    private final PlatformAudit audit;
    private final Map<String, KbIndex> loaded = new ConcurrentHashMap<>();

    public KnowledgeBaseService(KnowledgeBaseStore store, List<KbSourceFactory> sources, KbIndexFactory indexes, PlatformAudit audit) {
        this.store = store;
        sources.forEach(s -> this.sources.put(s.type(), s));
        this.indexes = indexes;
        this.audit = audit;
    }

    public KbSaved put(String tenant, String actor, String name, String sourceType, JsonNode options, Set<String> access) throws IOException {
        if (name == null || !name.matches("[a-z][a-z0-9-]{1,60}")) throw new IllegalArgumentException("knowledge base name must be lowercase letters, digits and '-'");
        KbSourceFactory source = source(sourceType);
        Set<String> groups = access == null ? Set.of() : Set.copyOf(access);
        KbIndex kb = indexes.create(tenant, name);
        int docs = kb.ingest(source.create(options, groups));
        store.put(tenant, new KbRecord(name, source.type(), options, groups));
        loaded.put(tenant + "/" + name, kb);
        audit.record(tenant, actor, "kb.put", name, Json.object().put("source", source.type()).put("documents", docs).put("chunks", kb.size()));
        return new KbSaved(name, docs, kb.size());
    }

    /** The loaded index, built from its source on first use; null when the tenant has no such knowledge base. */
    public KbIndex get(String tenant, String name) {
        if (name == null) return null;
        return loaded.computeIfAbsent(tenant + "/" + name, k -> store.find(tenant, name).map(rec -> {
            try {
                KbIndex kb = indexes.create(tenant, name);
                kb.ingest(source(rec.sourceType()).create(rec.sourceOptions(), rec.access()));
                return kb;
            } catch (IOException e) {
                throw new IllegalStateException("could not load knowledge base " + name);
            }
        }).orElse(null));
    }

    public List<KbRecord> list(String tenant) {
        return store.list(tenant);
    }

    private KbSourceFactory source(String type) {
        KbSourceFactory f = sources.get(type == null ? "folder" : type);
        if (f == null) throw new IllegalArgumentException("unknown knowledge base source '" + type + "'. Known: " + sources.keySet());
        return f;
    }
}
