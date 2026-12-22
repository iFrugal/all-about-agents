package com.lazydevs.agents.runtime.router;

import java.util.List;
import java.util.Set;

/**
 * How an agent picks models. {@code rules} are checked in order; the first that matches gives the candidate
 * list, otherwise {@code fallback} is used. Candidates are tried in order: a retryable failure (rate limit,
 * timeout, outage, output that fails validation) moves to the next one. A candidate whose circuit is open after
 * repeated failures is skipped until its cooldown ends; a rate limit is not such a failure. When every candidate failed
 * and some were rate limited, those are asked again after a pause (see {@link ModelRouter}).
 *
 * <p>Example: route short classification calls to a small model and everything else to a large one, each with
 * a second provider behind it.
 */
public record RouteSpec(List<Rule> rules, List<String> fallback, Integer breakerFailures, Integer breakerCooldownSeconds) {

    /** {@code tags}: all must be present on the call. {@code maxInputChars}: the call's input must be no longer. */
    public record Rule(String name, Set<String> tags, Integer maxInputChars, List<String> use) {
        public Rule {
            tags = tags == null ? Set.of() : Set.copyOf(tags);
            use = List.copyOf(use);
        }
    }

    public RouteSpec {
        rules = rules == null ? List.of() : List.copyOf(rules);
        fallback = fallback == null ? List.of() : List.copyOf(fallback);
    }

    public static RouteSpec of(String... models) {
        return new RouteSpec(List.of(), List.of(models), null, null);
    }

    public int breakerFailuresOrDefault() {
        return breakerFailures == null ? 3 : breakerFailures;
    }

    public int breakerCooldownOrDefault() {
        return breakerCooldownSeconds == null ? 60 : breakerCooldownSeconds;
    }
}
