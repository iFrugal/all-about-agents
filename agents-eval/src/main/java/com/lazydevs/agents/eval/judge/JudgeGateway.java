package com.lazydevs.agents.eval.judge;

/**
 * The single path for judge model calls: model pinning, caching and (from Phase 1) budgets and rate limits.
 * Scorers never call a provider directly.
 */
public interface JudgeGateway {
    JudgeResponse complete(JudgeRequest request);
}
