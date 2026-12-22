package dev.agentrel.app.harness;

import org.springframework.stereotype.Component;

import dev.agentrel.core.config.TargetSpec;
import dev.agentrel.core.target.Target;
import dev.agentrel.core.target.TargetContext;
import dev.agentrel.core.target.TargetFactory;

/** Target type "agent": runs one of the tenant's platform agents, so every agent can be evaluated. */
@Component
public class AgentTargetFactory implements TargetFactory {

    private final AgentService agents;

    public AgentTargetFactory(AgentService agents) {
        this.agents = agents;
    }

    @Override public String type() { return "agent"; }

    @Override
    public Target create(TargetSpec spec, TargetContext ctx) {
        return new AgentTarget(spec, agents, ctx.tenant());
    }
}
