package com.lazydevs.agents.eval.target;

import com.lazydevs.agents.eval.model.EvalCase;

/**
 * The agent under test, reached through an adapter. Adapters are the only components that know how to
 * call an agent; supporting a new framework means writing an adapter, not new scorers.
 */
public interface Target {

    /** Version string the user supplies (commit id, release tag). Pinned on every experiment. */
    String version();

    TargetResponse invoke(EvalCase evalCase, int trial) throws Exception;
}
