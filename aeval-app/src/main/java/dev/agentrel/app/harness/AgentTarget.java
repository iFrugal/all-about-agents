package dev.agentrel.app.harness;

import dev.agentrel.core.config.TargetSpec;
import dev.agentrel.core.json.Json;
import dev.agentrel.core.model.EvalCase;
import dev.agentrel.core.model.Trace;
import dev.agentrel.core.target.Target;
import dev.agentrel.core.target.TargetResponse;
import dev.agentrel.harness.api.ApiAgent;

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

    @Override
    public TargetResponse invoke(EvalCase c, int trial) {
        var def = agents.find(tenant, name, version).orElseThrow(() -> new IllegalArgumentException("no agent " + name));
        var in = c.input();
        Trace t;
        if (AgentDefinition.API.equals(def.kind())) {
            var req = in.isString() ? new ApiAgent.Request(null, null, in.asString(), null)
                    : new ApiAgent.Request(in.path("instructions").asString(null), in.get("data"), in.path("prompt").asString(""), null);
            t = agents.invoke(tenant, "eval", name, def.version(), req).trace();
        } else {
            t = agents.runNow(tenant, name, def.version(), in.isString() ? in.asString() : in.path("task").asString(Json.asText(in))).trace();
        }
        if (!Trace.OK.equals(t.status())) {
            throw new IllegalStateException(t.error() == null ? "agent run failed" : t.error());
        }
        return new TargetResponse(t.output(), t.toolCalls(), t.endState(), t.model(), t.usage(), t.spans(), t.securityEvents());
    }
}
