package com.lazydevs.agents.demo;

import java.nio.file.Path;

import com.lazydevs.agents.eval.config.TargetSpec;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.security.AuditLog;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.eval.target.Target;
import com.lazydevs.agents.eval.target.TargetResponse;

/**
 * In-process target for the retail demo (type "retail-sim"). Options: {@code promptVersion} ("v1" or "v2"),
 * {@code seed} (vary it between runs to emulate provider nondeterminism), {@code auditLog} (path).
 * The model is whatever the demo provider serves behind the alias, read on each run.
 */
public final class RetailTarget implements Target {

    private final TargetSpec spec;
    private final DemoProvider provider;
    private final AuditLog audit;

    public RetailTarget(TargetSpec spec, DemoProvider provider) {
        this.spec = spec;
        this.provider = provider;
        String auditPath = spec.options() == null ? null : spec.options().path("auditLog").asString(null);
        this.audit = auditPath == null ? null : new AuditLog(Path.of(auditPath), SecretRedactor.global());
    }

    public RetailTarget(TargetSpec spec) {
        this(spec, DemoProvider.atDefaultLocation());
    }

    @Override
    public String version() {
        return spec.version() == null ? "retail-agent@unversioned" : spec.version();
    }

    @Override
    public TargetResponse invoke(EvalCase c, int trial) {
        String prompt = spec.options() == null ? "v1" : spec.options().path("promptVersion").asString("v1");
        long seed = spec.options() == null ? 0 : spec.options().path("seed").asLong(0);
        String envSeed = System.getenv("AGENTS_DEMO_SEED");
        if (envSeed != null) {
            seed = Long.parseLong(envSeed);
        }
        ModelProfile model = ModelProfile.byName(provider.servedModel());
        return new SimulatedRetailAgent(model, prompt, seed, audit).run(c, trial);
    }
}
