package com.lazydevs.agents.eval.model;

/**
 * How often one scorer could not give a verdict in a run: {@code errors} of the {@code runs} case runs it was tried
 * on, with the reason from the first of them.
 */
public record ScorerErrors(int errors, int runs, String example) {
}
