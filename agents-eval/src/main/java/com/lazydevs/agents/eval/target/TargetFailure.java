package com.lazydevs.agents.eval.target;

import java.util.List;

import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.Usage;

/**
 * A call to the agent that failed, with what is known about it: why, the steps it took and the tokens they used. A
 * target that has no such record throws any other exception.
 */
public final class TargetFailure extends RuntimeException {

    private final transient ModelInfo model;
    private final transient Usage usage;
    private final transient List<Span> spans;

    public TargetFailure(String message, ModelInfo model, Usage usage, List<Span> spans) {
        super(message);
        this.model = model;
        this.usage = usage;
        this.spans = List.copyOf(spans);
    }

    public ModelInfo model() {
        return model;
    }

    public Usage usage() {
        return usage;
    }

    public List<Span> spans() {
        return spans;
    }
}
