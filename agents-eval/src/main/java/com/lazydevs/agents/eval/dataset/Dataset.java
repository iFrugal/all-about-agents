package com.lazydevs.agents.eval.dataset;

import java.util.List;

import com.lazydevs.agents.eval.model.EvalCase;

/** A named, content-hashed set of cases. The hash is the dataset's immutable version id. */
public record Dataset(String name, String hash, List<EvalCase> cases) {
    public Dataset {
        cases = List.copyOf(cases);
    }
}
