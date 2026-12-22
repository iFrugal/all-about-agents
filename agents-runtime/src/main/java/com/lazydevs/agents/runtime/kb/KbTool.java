package com.lazydevs.agents.runtime.kb;

import java.util.Set;
import java.util.function.Function;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.SecurityEvent;
import com.lazydevs.agents.eval.security.RunContext;
import com.lazydevs.agents.eval.security.SideEffect;
import com.lazydevs.agents.eval.security.Tool;
import com.lazydevs.agents.eval.security.ToolPolicy;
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

    /** The kb_search tool over one index, limited to what {@code groups} may see. */
    public static Tool tool(KbIndex kb, int topK, KbIndex.Mode mode, Set<String> groups, int maxCalls) {
        ToolPolicy policy = policy(maxCalls);
        var search = impl(kb, topK, mode, groups);
        return new Tool() {
            @Override public ToolPolicy policy() { return policy; }
            @Override public JsonNode call(JsonNode args) { return search.apply(args); }

            @Override
            public JsonNode call(JsonNode args, RunContext run) {
                // Once per run is enough, however often the agent searches.
                boolean told = run.events().stream().anyMatch(e -> SecurityEvent.KB_ACCESS_LIMITED.equals(e.type()));
                if (!told && kb.limitedFor(groups)) run.event(kb.limitedNotice());
                return call(args);
            }
        };
    }

    public static Function<JsonNode, JsonNode> impl(KbIndex kb, int topK, KbIndex.Mode mode, Set<String> groups) {
        return args -> {
            var out = Json.array();
            for (var r : kb.search(args.path("query").asString(""), topK, mode, groups)) {
                out.addObject().put("source", r.chunk().docId()).put("title", r.chunk().title()).put("text", r.chunk().text());
            }
            return out;
        };
    }
}
