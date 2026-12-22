package com.lazydevs.agents.server.harness;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.lazydevs.agents.api.agent.AgentDefinition;
import com.lazydevs.agents.api.store.TraceRedaction;

import com.lazydevs.agents.eval.config.TargetSpec;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.target.Target;
import com.lazydevs.agents.eval.target.TargetFailure;
import com.lazydevs.agents.eval.target.TargetResponse;
import com.lazydevs.agents.runtime.api.ApiAgent;
import tools.jackson.databind.JsonNode;

/**
 * Evals built in: target type "agent" runs a platform agent by name (options.agent, optional options.version).
 * API mode: case input is a prompt string or {prompt, data, instructions, messages}, as a trace records it; messages are
 * the turns before the prompt. Agentic: a task string or {task}. In a conversation the input is {messages} alone: for an
 * API-mode agent the newest message is the prompt and the others are the turns before it; an agentic agent gets the whole
 * input as its task.
 * options.groups lists the knowledge access groups the agent is called with; without it, limited passages stay hidden.
 */
public final class AgentTarget implements Target {

    private final AgentService agents;
    private final String tenant;
    private final String name;
    private final String version;
    private final Set<String> groups;

    public AgentTarget(TargetSpec spec, AgentService agents, String tenant) {
        this.agents = agents;
        this.tenant = tenant;
        this.name = spec.options() == null ? null : spec.options().path("agent").asString(null);
        this.version = spec.options() == null ? null : spec.options().path("version").asString(null);
        if (name == null) throw new IllegalArgumentException("target type agent needs options.agent");
        this.groups = groups(Json.orNull(spec.options().get("groups")));
    }

    private static Set<String> groups(JsonNode list) {
        if (list == null) return Set.of();
        Set<String> out = new LinkedHashSet<>();
        boolean names = list.isArray();
        for (JsonNode g : list) {
            names &= g.isString();
            out.add(g.asString(""));
        }
        if (!names) throw new IllegalArgumentException("options.groups must be a list of access group names");
        return out;
    }

    /** API mode keeps no state between calls, so what was said before goes along as the turns before the prompt. */
    private ApiAgent.Request request(JsonNode in) {
        if (in.isString()) return new ApiAgent.Request(null, null, in.asString(), groups);
        List<ApiAgent.Turn> turns = new ArrayList<>();
        for (JsonNode m : in.path("messages")) turns.add(new ApiAgent.Turn(m.path("role").asString(null), Json.asText(m.get("content"))));
        String prompt = in.path("prompt").asString("");
        if (!in.has("prompt") && !turns.isEmpty()) prompt = turns.removeLast().content();
        return new ApiAgent.Request(in.path("instructions").asString(null), in.get("data"), prompt, groups, turns);
    }

    @Override
    public String version() {
        return agents.find(tenant, name, version).map(d -> d.name() + "@" + d.version()).orElse(name + "@unknown");
    }

    /** {@link AgentRuntime} counts every call as it is made, also failed, repeated and timed out ones. */
    @Override
    public boolean usageCounted() {
        return true;
    }

    @Override
    public TargetResponse invoke(EvalCase c, int trial) {
        var def = agents.find(tenant, name, version).orElseThrow(() -> new IllegalArgumentException("no agent " + name));
        var in = c.input();
        Trace t;
        if (AgentDefinition.API.equals(def.kind())) {
            t = agents.invokeNow(tenant, name, def.version(), request(in)).trace();
        } else {
            t = agents.runNow(tenant, name, def.version(), in.isString() ? in.asString() : in.path("task").asString(Json.asText(in)), groups).trace();
        }
        if (!Trace.OK.equals(t.status())) {
            throw new TargetFailure(t.error() == null ? "agent run failed" : t.error(), t.model(), t.usage(), TraceRedaction.spans(t.spans()));
        }
        return new TargetResponse(t.output(), t.toolCalls(), t.endState(), t.model(), t.usage(), TraceRedaction.spans(t.spans()), t.securityEvents());
    }
}
