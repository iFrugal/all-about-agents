package com.lazydevs.agents.api.store;

import java.util.List;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.privacy.PiiRedactor;
import com.lazydevs.agents.eval.security.SecretRedactor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The redaction every {@link TraceStore} applies before writing, shared so each backend redacts the same way. Secrets go
 * first: a secret with an address or a number in it would no longer be found once that was masked as personal data.
 */
public final class TraceRedaction {

    private static final List<String> KEEP = List.of("schemaVersion", "caseId", "trial", "targetVersion", "status", "model", "usage",
            "start", "end");

    private TraceRedaction() {}

    /** The trace as stored: secrets always removed, personal data removed when {@code redactPii}, identity fields kept. */
    public static String trace(Trace t, boolean redactPii) {
        return SecretRedactor.global().redact(Json.write(redactPii ? scrub(t) : Json.tree(t)));
    }

    /** The steps with their inputs redacted as in {@link #trace}, for a trace that is kept inside an eval result. */
    public static List<Span> spans(List<Span> spans) {
        return spans.stream().map(s -> new Span(s.id(), s.parentId(), s.type(), s.name(),
                PiiRedactor.all().redact(SecretRedactor.global().redact(s.input())), s.output(), s.start(), s.end(), s.tokens(), s.cost(),
                s.error())).toList();
    }

    /** The raw payload as stored, or null. */
    public static String raw(JsonNode raw, boolean redactPii) {
        return raw == null ? null : SecretRedactor.global().redact(Json.write(redactPii ? PiiRedactor.all().redact(SecretRedactor.global().redact(raw)) : raw));
    }

    private static JsonNode scrub(Trace t) {
        ObjectNode tree = (ObjectNode) SecretRedactor.global().redact(Json.tree(t));
        ObjectNode out = (ObjectNode) PiiRedactor.all().redact(tree);
        KEEP.forEach(k -> {
            if (tree.has(k)) {
                out.set(k, tree.get(k));
            }
        });
        return out;
    }
}
