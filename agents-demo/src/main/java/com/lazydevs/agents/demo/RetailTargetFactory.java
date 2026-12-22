package com.lazydevs.agents.demo;

import com.lazydevs.agents.eval.config.TargetSpec;
import com.lazydevs.agents.eval.target.Target;
import com.lazydevs.agents.eval.target.TargetContext;
import com.lazydevs.agents.eval.target.TargetFactory;

/** Target type "retail-sim", found with ServiceLoader when the demo jar is on the classpath. */
public final class RetailTargetFactory implements TargetFactory {
    @Override public String type() { return "retail-sim"; }
    @Override public Target create(TargetSpec spec, TargetContext ctx) { return new RetailTarget(spec); }
}
