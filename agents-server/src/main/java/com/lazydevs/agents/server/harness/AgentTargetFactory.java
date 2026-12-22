package com.lazydevs.agents.server.harness;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.config.TargetSpec;
import com.lazydevs.agents.eval.target.Target;
import com.lazydevs.agents.eval.target.TargetContext;
import com.lazydevs.agents.eval.target.TargetFactory;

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
