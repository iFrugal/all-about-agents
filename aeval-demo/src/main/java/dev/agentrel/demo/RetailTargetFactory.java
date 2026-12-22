package dev.agentrel.demo;

import dev.agentrel.core.config.TargetSpec;
import dev.agentrel.core.target.Target;
import dev.agentrel.core.target.TargetContext;
import dev.agentrel.core.target.TargetFactory;

/** Target type "retail-sim", found with ServiceLoader when the demo jar is on the classpath. */
public final class RetailTargetFactory implements TargetFactory {
    @Override public String type() { return "retail-sim"; }
    @Override public Target create(TargetSpec spec, TargetContext ctx) { return new RetailTarget(spec); }
}
