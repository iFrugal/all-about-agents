package com.lazydevs.agents.server.harness.store.jdbc;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.lazydevs.agents.server.harness.store.KnowledgeBaseStore;
import com.lazydevs.agents.eval.json.Json;
import tools.jackson.core.type.TypeReference;

@Repository
public class JdbcKnowledgeBaseStore implements KnowledgeBaseStore {

    private static final String COLS = "name, folder, access_json, source_type, source_options";

    private final JdbcClient jdbc;

    public JdbcKnowledgeBaseStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void put(String tenant, KbRecord kb) {
        String folder = "folder".equals(kb.sourceType()) ? kb.sourceOptions().path("folder").asString(null) : null;
        jdbc.sql("delete from knowledge_bases where tenant_id = ? and name = ?").params(tenant, kb.name()).update();
        jdbc.sql("insert into knowledge_bases (tenant_id, name, folder, access_json, source_type, source_options) values (?, ?, ?, ?, ?, ?)")
                .params(tenant, kb.name(), folder, Json.write(kb.access()), kb.sourceType(), Json.write(kb.sourceOptions())).update();
    }

    @Override
    public Optional<KbRecord> find(String tenant, String name) {
        return jdbc.sql("select " + COLS + " from knowledge_bases where tenant_id = ? and name = ?")
                .params(tenant, name).query().listOfRows().stream().findFirst().map(JdbcKnowledgeBaseStore::toRecord);
    }

    @Override
    public List<KbRecord> list(String tenant) {
        return jdbc.sql("select " + COLS + " from knowledge_bases where tenant_id = ? order by name")
                .param(tenant).query().listOfRows().stream().map(JdbcKnowledgeBaseStore::toRecord).toList();
    }

    private static KbRecord toRecord(Map<String, Object> row) {
        String type = (String) row.get("source_type");
        String opts = (String) row.get("source_options");
        var options = opts != null ? Json.parse(opts) : Json.object().put("folder", (String) row.get("folder"));
        String access = (String) row.get("access_json");
        Set<String> groups = access == null ? Set.of() : Json.MAPPER.readValue(access, new TypeReference<Set<String>>() {});
        return new KbRecord((String) row.get("name"), type == null ? "folder" : type, options, groups);
    }
}
