package dev.agentrel.app.service.targets;

import org.springframework.stereotype.Component;

import dev.agentrel.app.store.TraceStore;
import dev.agentrel.core.config.TargetSpec;
import dev.agentrel.core.target.Target;
import dev.agentrel.core.target.TargetContext;
import dev.agentrel.core.target.TargetFactory;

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
