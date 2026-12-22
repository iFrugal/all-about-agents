package com.lazydevs.agents.eval.scoring.builtin;

import java.util.List;

import com.lazydevs.agents.eval.json.SchemaValidator;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.scoring.Scorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import tools.jackson.databind.JsonNode;

/**
 * Validates structured output against a JSON Schema from the expectation or from config.schema. A reply in text is parsed
 * as JSON, unless the schema asks for a string: then the text itself is what it describes.
 */
public final class JsonSchemaScorer implements Scorer {
    @Override public String type() { return "json_schema"; }
    @Override public String version() { return "json_schema/2"; }
    @Override public boolean needsExpectation() { return false; }

    @Override
    public ScoreResult score(EvalCase c, Trace t, JsonNode expected, JsonNode config, ScorerContext ctx) {
        JsonNode schema = expected != null ? expected : (config == null ? null : config.get("schema"));
        if (schema == null) {
            return ScoreResult.error("no schema in the expectation or in config.schema");
        }
        JsonNode out = Outputs.json(t, config);
        JsonNode text = Outputs.value(t, config);
        if (text.isString() && wantsText(schema)) {
            // {"type": ["string", "object"]} may mean either.
            if (!SchemaValidator.validate(schema, text).isEmpty() && !out.isString() && SchemaValidator.validate(schema, out).isEmpty()) {
                return ScoreResult.pass("output matches the schema");
            }
            out = text;
        } else if (out.isString()) {
            return ScoreResult.fail("output is not JSON");
        }
        List<String> errors = SchemaValidator.validate(schema, out);
        return ScoreResult.of(errors.isEmpty(), errors.isEmpty() ? "output matches the schema"
                : String.join("; ", errors.subList(0, Math.min(5, errors.size()))));
    }

    /** Whether the schema says that the value is, or may be, a string. One that does not name a type wants JSON. */
    private static boolean wantsText(JsonNode schema) {
        for (JsonNode type : schema.path("type").isArray() ? schema.path("type") : List.of(schema.path("type"))) {
            if ("string".equals(type.asString(""))) return true;
        }
        if (schema.has("type")) return false;
        if (schema.path("const").isString()) return true;
        for (JsonNode value : schema.path("enum")) {
            if (value.isString()) return true;
        }
        for (String any : List.of("anyOf", "oneOf", "allOf")) {
            for (JsonNode s : schema.path(any)) {
                if (wantsText(s)) return true;
            }
        }
        return false;
    }
}
