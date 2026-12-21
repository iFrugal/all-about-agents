package dev.agentrel.harness.kb;

import java.util.Set;
import java.util.function.Function;

import dev.agentrel.core.json.Json;
import dev.agentrel.core.security.SideEffect;
import dev.agentrel.core.security.ToolPolicy;
import tools.jackson.databind.JsonNode;

/** Exposes a knowledge base to agentic agents as the read-only tool "kb_search". Its results are untrusted. */
public final class KbTool {
    private KbTool() {}

    public static final String NAME = "kb_search";

    public static ToolPolicy policy(int maxCalls) {
        return new ToolPolicy(NAME, "Search the knowledge base. Returns the most relevant passages with their source.", SideEffect.READ,
                Json.parse("""
                        {"type":"object","properties":{"query":{"type":"string","minLength":2,"maxLength":500}},
                         "required":["query"],"additionalProperties":false}"""),
                false, false, maxCalls, Set.of());
    }

    public static Function<JsonNode, JsonNode> impl(KnowledgeBase kb, int topK, KnowledgeBase.Mode mode, Set<String> groups) {
        return args -> {
            var out = Json.array();
            for (var r : kb.search(args.path("query").asString(""), topK, mode, groups)) {
                out.addObject().put("source", r.chunk().docId()).put("title", r.chunk().title()).put("text", r.chunk().text());
            }
            return out;
        };
    }
}
