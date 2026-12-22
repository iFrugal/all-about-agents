package com.lazydevs.agents.api.agent;

import java.util.List;
import java.util.Set;

import com.lazydevs.agents.runtime.agentic.AgentSpec;
import com.lazydevs.agents.runtime.api.ApiAgentSpec;
import com.lazydevs.agents.runtime.kb.KbTool;

/**
 * What the UI or API saves for an agent. kind "api": {@code api} holds the API-mode spec. kind "agentic":
 * {@code agent} holds the loop spec, {@code tools} its HTTP tools, and {@code knowledgeBase} adds kb_search: it is always
 * in {@code agent.tools} then, also for a definition that was saved without it. An agent may also list tools the platform provides (see {@link com.lazydevs.agents.api.tool.ToolProvider}) in {@code agent.tools}.
 */
public record AgentDefinition(String kind, ApiAgentSpec api, AgentSpec agent, List<HttpToolDef> tools,
                              ApiAgentSpec.Retrieval knowledgeBase) {
    public static final String API = "api";
    public static final String AGENTIC = "agentic";

    public AgentDefinition {
        tools = tools == null ? List.of() : List.copyOf(tools);
        if (AGENTIC.equals(kind) && agent != null && knowledgeBase != null) agent = agent.withTool(KbTool.NAME);
    }

    public String name() {
        return API.equals(kind) ? api.name() : agent.name();
    }

    public String version() {
        return API.equals(kind) ? api.version() : agent.version();
    }

    /** @param platformTools names of the tools the platform offers this tenant */
    public void validate(Set<String> platformTools) {
        if (API.equals(kind)) {
            if (api == null || api.route() == null) throw new IllegalArgumentException("an api agent needs api.route");
            api.validate();
            check(api.name(), api.version());
        } else if (AGENTIC.equals(kind)) {
            if (agent == null || agent.route() == null) throw new IllegalArgumentException("an agentic agent needs agent.route");
            check(agent.name(), agent.version());
            tools.forEach(HttpToolDef::validate);
            for (HttpToolDef t : tools) {
                if (com.lazydevs.agents.runtime.agentic.Subagent.isSubagent(t.name())) {
                    throw new IllegalArgumentException("tool names starting with " + com.lazydevs.agents.runtime.agentic.Subagent.PREFIX + " are for subagents");
                }
                if (platformTools.contains(t.name())) throw new IllegalArgumentException("tool name '" + t.name() + "' is taken by a platform tool");
                if (knowledgeBase != null && KbTool.NAME.equals(t.name())) throw new IllegalArgumentException("tool name '" + t.name() + "' is taken by the search of the knowledge base");
            }
            for (String t : agent.tools()) {
                boolean known = tools.stream().anyMatch(d -> d.name().equals(t))
                        || platformTools.contains(t)
                        || (knowledgeBase != null && KbTool.NAME.equals(t))
                        || com.lazydevs.agents.runtime.agentic.Subagent.isSubagent(t);
                if (!known) throw new IllegalArgumentException("agent lists tool '" + t + "' with no definition");
            }
        } else {
            throw new IllegalArgumentException("kind must be api or agentic");
        }
    }

    private static void check(String name, String version) {
        if (name == null || !name.matches("[a-z][a-z0-9-]{1,60}")) throw new IllegalArgumentException("name must be lowercase letters, digits and '-'");
        if (version == null || !version.matches("[A-Za-z0-9._-]{1,40}")) throw new IllegalArgumentException("version is required");
    }
}
