package dev.agentrel.app.store;

import java.util.List;

import dev.agentrel.core.json.Json;
import dev.agentrel.core.model.Trace;
import dev.agentrel.core.privacy.PiiRedactor;
import dev.agentrel.core.security.SecretRedactor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** The redaction every {@link TraceStore} applies before writing, shared so each backend redacts the same way. */
public final class TraceRedaction {

    private static final List<String> KEEP = List.of("schemaVersion", "caseId", "trial", "targetVersion", "status", "model", "usage",
            "start", "end");

    private TraceRedaction() {}

    /** The trace as stored: secrets always removed, personal data removed when {@code redactPii}, identity fields kept. */
    public static String trace(Trace t, boolean redactPii) {
        return SecretRedactor.global().redact(Json.write(redactPii ? scrub(t) : Json.tree(t)));
    }

    /** The raw payload as stored, or null. */
    public static String raw(JsonNode raw, boolean redactPii) {
        return raw == null ? null : SecretRedactor.global().redact(Json.write(redactPii ? PiiRedactor.all().redact(raw) : raw));
    }

    private static JsonNode scrub(Trace t) {
        ObjectNode tree = (ObjectNode) Json.tree(t);
        ObjectNode out = (ObjectNode) PiiRedactor.all().redact(tree);
        KEEP.forEach(k -> {
            if (tree.has(k)) {
                out.set(k, tree.get(k));
            }
        });
        return out;
    }
}
