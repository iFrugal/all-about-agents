package com.lazydevs.agents.eval.scoring.builtin;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Trace;
import tools.jackson.databind.JsonNode;

/** Helpers shared by the output scorers: pick the scored value and read config with defaults. */
final class Outputs {

    private Outputs() {}

    /** The value to score: the trace output, or the value at config.path when set. Strings that hold JSON are parsed. */
    static JsonNode value(Trace t, JsonNode config) {
        JsonNode out = t.output() == null ? Json.text("") : t.output();
        String path = cfgText(config, "path", null);
        if (path != null) {
            if (out.isString()) {
                out = Json.parseLenient(out.stringValue());
            }
            out = Json.at(out, path);
        }
        return out;
    }

    static String text(Trace t, JsonNode config) {
        return Json.asText(value(t, config));
    }

    static JsonNode json(Trace t, JsonNode config) {
        JsonNode v = value(t, config);
        return v.isString() ? Json.parseLenient(v.stringValue()) : v;
    }

    static String cfgText(JsonNode config, String key, String def) {
        if (config == null || !config.has(key) || config.get(key).isNull()) {
            return def;
        }
        return config.get(key).asString();
    }

    static boolean cfgBool(JsonNode config, String key, boolean def) {
        return config == null || !config.has(key) ? def : config.get(key).asBoolean();
    }

    static double cfgNum(JsonNode config, String key, double def) {
        return config == null || !config.has(key) ? def : config.get(key).asDouble();
    }

    static String norm(String s, boolean caseSensitive, boolean collapseWhitespace) {
        String r = s.strip();
        if (collapseWhitespace) {
            r = r.replaceAll("\\s+", " ");
        }
        return caseSensitive ? r : r.toLowerCase();
    }
}
