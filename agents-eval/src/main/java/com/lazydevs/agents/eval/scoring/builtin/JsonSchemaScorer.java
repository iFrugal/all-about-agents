package com.lazydevs.agents.eval.scoring.builtin;

import java.util.List;

import com.lazydevs.agents.eval.json.SchemaValidator;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.scoring.Scorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import tools.jackson.databind.JsonNode;

/** Validates structured output against a JSON Schema from the expectation or from config.schema. */
public final class JsonSchemaScorer implements Scorer {
    @Override public String type() { return "json_schema"; }
    @Override public String version() { return "json_schema/1"; }
    @Override public boolean needsExpectation() { return false; }

    @Override
    public ScoreResult score(EvalCase c, Trace t, JsonNode expected, JsonNode config, ScorerContext ctx) {
        JsonNode schema = expected != null ? expected : (config == null ? null : config.get("schema"));
        if (schema == null) {
            return ScoreResult.error("no schema in the expectation or in config.schema");
        }
        JsonNode out = Outputs.json(t, config);
        if (out.isString()) {
            return ScoreResult.fail("output is not JSON");
        }
        List<String> errors = SchemaValidator.validate(schema, out);
        return ScoreResult.of(errors.isEmpty(), errors.isEmpty() ? "output matches the schema"
                : String.join("; ", errors.subList(0, Math.min(5, errors.size()))));
    }
}
