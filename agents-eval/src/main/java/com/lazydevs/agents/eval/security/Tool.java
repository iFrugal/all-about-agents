package com.lazydevs.agents.eval.security;

import tools.jackson.databind.JsonNode;

/**
 * A tool an agent can call. The policy carries its name, description, argument schema, side effect, approval
 * rule and call budget; {@link GuardedToolbox} enforces that policy on every call, so an implementation only does
 * the work. Implementations: HTTP contracts configured in the UI, knowledge-base search, and plugins.
 */
public interface Tool {

    ToolPolicy policy();

    /** Does the work. Arguments have already passed the policy's schema and the guard. */
    JsonNode call(JsonNode args);

    default String name() {
        return policy().name();
    }

    static Tool of(ToolPolicy policy, java.util.function.Function<JsonNode, JsonNode> impl) {
        return new Tool() {
            @Override public ToolPolicy policy() { return policy; }
            @Override public JsonNode call(JsonNode args) { return impl.apply(args); }
        };
    }
}
