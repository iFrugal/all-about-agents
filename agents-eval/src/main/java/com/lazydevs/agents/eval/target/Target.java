package com.lazydevs.agents.eval.target;

import com.lazydevs.agents.eval.model.EvalCase;

/**
 * The agent under test, reached through an adapter. Adapters are the only components that know how to
 * call an agent; supporting a new framework means writing an adapter, not new scorers.
 */
public interface Target {

    /** Version string the user supplies (commit id, release tag). Pinned on every experiment. */
    String version();

    /**
     * Whether the platform already counts the tokens and cost of this target's calls as they are made, as it does for
     * its own agents. Otherwise the eval run adds what the responses report.
     */
    default boolean usageCounted() {
        return false;
    }

    /**
     * Calls the agent once. Any exception makes this attempt fail; throw a {@link TargetFailure} when the tokens that the
     * failed call used are known.
     */
    TargetResponse invoke(EvalCase evalCase, int trial) throws Exception;
}
