package com.lazydevs.agents.eval.dataset;

import java.util.List;

import com.lazydevs.agents.eval.model.EvalCase;

/**
 * A named, content-hashed set of cases. The hash is the dataset's immutable version id. Cases tagged
 * {@value #HOLDOUT} are a holdout set: day-to-day runs leave them out, and only the release gate runs them, so an
 * agent tuned on everyday results is still checked on cases nobody tuned it on.
 */
public record Dataset(String name, String hash, List<EvalCase> cases) {

    public static final String HOLDOUT = "holdout";
    private static final String WITHOUT = "-no-holdout";

    public Dataset {
        cases = List.copyOf(cases);
    }

    public static boolean holdout(EvalCase c) {
        return c.tags().contains(HOLDOUT);
    }

    public long holdoutCount() {
        return cases.stream().filter(Dataset::holdout).count();
    }

    /** The dataset a hash stands for, whether or not its holdout set was left out. */
    public static String fullHash(String hash) {
        return hash != null && hash.endsWith(WITHOUT) ? hash.substring(0, hash.length() - WITHOUT.length()) : hash;
    }

    /** The cases a day-to-day run uses: all but the holdout set. The hash says the holdout was left out. */
    public Dataset withoutHoldout() {
        if (holdoutCount() == 0) return this;
        return new Dataset(name, hash + WITHOUT, cases.stream().filter(c -> !holdout(c)).toList());
    }
}
