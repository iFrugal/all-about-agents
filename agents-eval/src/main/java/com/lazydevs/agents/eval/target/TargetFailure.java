package com.lazydevs.agents.eval.target;

import java.util.List;

import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.Usage;

/**
 * A call to the agent that failed, with what is known about it: why, the steps it took and the tokens they used, so that
 * the case shows them and the run's totals include them. A target that has no such record throws any other exception.
 */
public final class TargetFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final transient ModelInfo model;
    private final transient Usage usage;
    private final transient List<Span> spans;

    public TargetFailure(String message, ModelInfo model, Usage usage, List<Span> spans) {
        super(message);
        this.model = model;
        this.usage = usage;
        this.spans = spans == null ? null : List.copyOf(spans);
    }

    /** The failure that ended a call. Of any other exception only the kind and the message are known. */
    public static TargetFailure of(Throwable e) {
        if (e instanceof TargetFailure f) return f;
        var f = new TargetFailure(e.getClass().getSimpleName() + ": " + e.getMessage(), null, null, null);
        f.initCause(e);
        return f;
    }

    public ModelInfo model() {
        return model == null ? ModelInfo.UNKNOWN : model;
    }

    public Usage usage() {
        return usage == null ? Usage.ZERO : usage;
    }

    public List<Span> spans() {
        return spans == null ? List.of() : spans;
    }
}
