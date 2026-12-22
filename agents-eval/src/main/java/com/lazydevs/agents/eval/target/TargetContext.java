package com.lazydevs.agents.eval.target;

/**
 * What a target factory may use besides its spec: the tenant the run belongs to (so a target only ever sees that
 * tenant's data) and the registry itself, for targets that wrap another target.
 */
public record TargetContext(String tenant, TargetRegistry registry) {}
