package com.lazydevs.agents.server.service.targets;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.store.TraceStore;
import com.lazydevs.agents.eval.config.TargetSpec;
import com.lazydevs.agents.eval.target.Target;
import com.lazydevs.agents.eval.target.TargetContext;
import com.lazydevs.agents.eval.target.TargetFactory;

/** Target type "traces": scores stored traces of the run's own tenant. */
@Component
public class ImportedTraceTargetFactory implements TargetFactory {

    private final TraceStore traces;

    public ImportedTraceTargetFactory(TraceStore traces) {
        this.traces = traces;
    }

    @Override public String type() { return "traces"; }

    @Override
    public Target create(TargetSpec spec, TargetContext ctx) {
        return new ImportedTraceTarget(spec, traces, ctx.tenant());
    }
}
