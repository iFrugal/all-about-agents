package com.lazydevs.agents.eval.judge;

/** Raw judge reply plus the model id the provider reported, for drift attribution of the judge itself. */
public record JudgeResponse(String text, String reportedModel, boolean cached) {
    public JudgeResponse asCached() {
        return new JudgeResponse(text, reportedModel, true);
    }
}
