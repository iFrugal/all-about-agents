package com.lazydevs.agents.server.service.targets;

import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.eval.config.TargetSpec;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.target.Target;
import com.lazydevs.agents.eval.target.TargetResponse;
import com.lazydevs.agents.server.harness.AgentRuntime;

/**
 * Target type "traces": scores traces that were already produced (imported over OpenTelemetry or sampled
 * from production) instead of calling the agent. The case id links a dataset case to its trace.
 */
public final class ImportedTraceTarget implements Target {

    private final TargetSpec spec;
    private final TraceStore store;
    private final String tenant;

    public ImportedTraceTarget(TargetSpec spec, TraceStore store, String tenant) {
        this.spec = spec;
        this.store = store;
        this.tenant = tenant;
    }

    @Override
    public String version() {
        return spec.version() == null ? "imported-traces" : spec.version();
    }

    private String source() {
        return spec.options() == null ? "otel" : spec.options().path("source").asString("otel");
    }

    /** Traces of the platform's own agents were counted when the agent was called. */
    @Override
    public boolean usageCounted() {
        return source().startsWith(AgentRuntime.TRACE_SOURCE);
    }

    @Override
    public TargetResponse invoke(EvalCase c, int trial) {
        String source = source();
        Trace t = store.latest(tenant, source, c.id())
                .orElseThrow(() -> new IllegalStateException("no imported trace for case " + c.id() + " from " + source));
        if (!t.ok()) {
            throw new IllegalStateException("imported trace recorded an error: " + t.error());
        }
        return new TargetResponse(t.output(), t.toolCalls(), t.endState(), t.model(), t.usage(), t.spans(), t.securityEvents());
    }
}
