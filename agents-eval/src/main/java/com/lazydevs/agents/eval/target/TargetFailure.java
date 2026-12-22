package com.lazydevs.agents.eval.target;

import com.lazydevs.agents.eval.model.Usage;

/** A call to the agent that failed after it had used tokens, so that the run's totals still include them. */
public final class TargetFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient Usage usage;

    public TargetFailure(String message, Usage usage) {
        super(message);
        this.usage = usage;
    }

    public Usage usage() {
        return usage == null ? Usage.ZERO : usage;
    }

    /** What is known to have been used before {@code e} ended a call. */
    public static Usage usageOf(Throwable e) {
        return e instanceof TargetFailure f ? f.usage() : Usage.ZERO;
    }
}
