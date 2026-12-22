package com.lazydevs.agents.eval.json;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import tools.jackson.databind.JsonNode;

/** JSON Schema (2020-12) validation with compiled schemas cached by content. */
public final class SchemaValidator {

    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    private static final Map<String, Schema> CACHE = new ConcurrentHashMap<>();

    private SchemaValidator() {}

    /** Returns the validation errors, empty when the instance is valid. */
    public static List<String> validate(JsonNode schema, JsonNode instance) {
        Schema compiled = CACHE.computeIfAbsent(Json.canonical(schema), k -> REGISTRY.getSchema(schema));
        return compiled.validate(instance).stream().map(e -> e.getInstanceLocation() + ": " + e.getMessage()).toList();
    }
}
