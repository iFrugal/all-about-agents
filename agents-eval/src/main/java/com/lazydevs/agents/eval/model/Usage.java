package com.lazydevs.agents.eval.model;

/**
 * Tokens and cost. When the price of a model is not known, its cost is not known either: {@code costUnknown} is true and
 * {@code costUsd} holds only the part that is known, so a total over priced and unpriced calls is partial and says so.
 */
public record Usage(long inputTokens, long outputTokens, double costUsd, Boolean costUnknown) {
    public static final Usage ZERO = new Usage(0, 0, 0);

    /** Stored usage from before unknown costs were recorded has no flag, and its cost was always written as 0. */
    public Usage {
        costUnknown = costUnknown == null ? costUsd == 0 && inputTokens + outputTokens > 0 : costUnknown;
    }

    /** Usage with a known cost, which is 0 for a call that is really free. */
    public Usage(long inputTokens, long outputTokens, double costUsd) {
        this(inputTokens, outputTokens, costUsd, false);
    }

    public static Usage unpriced(long inputTokens, long outputTokens) {
        return new Usage(inputTokens, outputTokens, 0, true);
    }

    public Usage plus(Usage o) {
        return new Usage(inputTokens + o.inputTokens, outputTokens + o.outputTokens, costUsd + o.costUsd, costUnknown || o.costUnknown);
    }

    /** The cost as text for people: an amount, "price unknown", or an amount marked as partial. */
    public static String cost(double costUsd, boolean costUnknown) {
        if (costUnknown && costUsd == 0) return "price unknown";
        return String.format("$%.4f", costUsd) + (costUnknown ? " (partial)" : "");
    }
}
