package com.lazydevs.agents.eval.judge;

import com.lazydevs.agents.eval.model.Usage;

/**
 * Raw judge reply plus the model id the provider reported, for drift attribution of the judge itself. {@code usage} is
 * what the call used, null when the gateway does not say.
 */
public record JudgeResponse(String text, String reportedModel, boolean cached, Usage usage) {
    public JudgeResponse(String text, String reportedModel, boolean cached) {
        this(text, reportedModel, cached, null);
    }

    public JudgeResponse asCached() {
        return new JudgeResponse(text, reportedModel, true, Usage.ZERO);
    }
}
