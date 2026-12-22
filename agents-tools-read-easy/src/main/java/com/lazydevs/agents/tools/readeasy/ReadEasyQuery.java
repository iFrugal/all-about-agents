package com.lazydevs.agents.tools.readeasy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.lazydevs.agents.eval.json.Json;
import tools.jackson.databind.JsonNode;

/**
 * One query from a Read-Easy query file, limited to what a read-only tool needs. A feature that runs code or
 * templates over database rows is refused rather than ignored, so a query never behaves differently here without
 * anyone noticing.
 */
record ReadEasyQuery(String id, String readerId, String raw, Map<String, Param> params) {

    record Param(ArgType type, boolean required, String pattern, JsonNode defaultValue) {}

    private static final List<String> UNSUPPORTED = List.of("rowTransformer", "cacheFetchInstruction");

    /** The queries of one file by name. They are parsed only when a tool uses them. */
    static Map<String, JsonNode> file(String source, String yaml) {
        JsonNode queries;
        try {
            queries = Json.YAML.readTree(yaml).path("queries");
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(source + " is not valid YAML", e);
        }
        if (!queries.isObject()) throw new IllegalArgumentException(source + " has no queries");
        Map<String, JsonNode> out = new LinkedHashMap<>();
        queries.properties().forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    static ReadEasyQuery parse(String id, JsonNode q) {
        for (String field : UNSUPPORTED) {
            if (q.hasNonNull(field)) throw new IllegalArgumentException("query " + id + ": " + field + " is not supported in agent tools");
        }
        if (!"JSON".equalsIgnoreCase(q.path("rawFormat").asString("JSON"))) {
            throw new IllegalArgumentException("query " + id + ": only rawFormat JSON is supported in agent tools");
        }
        String raw = q.path("raw").asString("");
        if (raw.isBlank()) throw new IllegalArgumentException("query " + id + " has no raw template");
        Map<String, Param> params = new LinkedHashMap<>();
        q.path("params").properties().forEach(e -> params.put(e.getKey(), param(id, e.getKey(), e.getValue())));
        return new ReadEasyQuery(id, q.path("readerId").asString("default"), raw, params);
    }

    private static Param param(String id, String name, JsonNode p) {
        String at = "query " + id + ", param " + name;
        if (!name.matches("[A-Za-z][A-Za-z0-9_]{0,60}") || QueryTemplate.RESERVED.contains(name)) {
            throw new IllegalArgumentException(at + ": this name cannot be used");
        }
        if (p.hasNonNull("jsFunctionName")) throw new IllegalArgumentException(at + ": jsFunctionName is not supported in agent tools");
        String type = p.path("typeFqcn").asString(p.path("type").asString("STRING"));
        String pattern = p.path("regexValidator").asString(p.path("pattern").asString(""));
        try {
            if (!pattern.isEmpty()) java.util.regex.Pattern.compile(pattern);
            return new Param(ArgType.of(type), p.path("required").asBoolean(false), pattern.isEmpty() ? null : pattern,
                    p.hasNonNull("defaultValue") ? p.get("defaultValue") : null);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(at + ": " + e.getMessage(), e);
        }
    }
}
