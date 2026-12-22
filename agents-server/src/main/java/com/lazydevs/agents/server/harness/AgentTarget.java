package com.lazydevs.agents.server.harness;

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

/**
 * Evals built in: target type "agent" runs a platform agent by name (options.agent, optional options.version).
 * API mode: case input is a prompt string or {prompt, data, instructions}. Agentic: a task string or {task}.
 */
public final class AgentTarget implements Target {

    private final AgentService agents;
    private final String tenant;
    private final String name;
    private final String version;

    public AgentTarget(TargetSpec spec, AgentService agents, String tenant) {
        this.agents = agents;
        this.tenant = tenant;
        this.name = spec.options() == null ? null : spec.options().path("agent").asString(null);
        this.version = spec.options() == null ? null : spec.options().path("version").asString(null);
        if (name == null) throw new IllegalArgumentException("target type agent needs options.agent");
    }

    @Override
    public String version() {
        return agents.find(tenant, name, version).map(d -> d.name() + "@" + d.version()).orElse(name + "@unknown");
    }

    /** {@link AgentRuntime} counts every call, also failed and repeated ones that no result shows. */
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
            var req = in.isString() ? new ApiAgent.Request(null, null, in.asString(), null)
                    : new ApiAgent.Request(in.path("instructions").asString(null), in.get("data"), in.path("prompt").asString(""), null);
            t = agents.invokeNow(tenant, name, def.version(), req).trace();
        } else {
            t = agents.runNow(tenant, name, def.version(), in.isString() ? in.asString() : in.path("task").asString(Json.asText(in))).trace();
        }
        if (!Trace.OK.equals(t.status())) {
            throw new TargetFailure(t.error() == null ? "agent run failed" : t.error(), t.model(), t.usage(), TraceRedaction.spans(t.spans()));
        }
        return new TargetResponse(t.output(), t.toolCalls(), t.endState(), t.model(), t.usage(), TraceRedaction.spans(t.spans()), t.securityEvents());
    }
}
