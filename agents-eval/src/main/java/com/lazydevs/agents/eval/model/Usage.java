package com.lazydevs.agents.eval.model;

public record Usage(long inputTokens, long outputTokens, double costUsd) {
    public Usage plus(Usage o) {
        return new Usage(inputTokens + o.inputTokens, outputTokens + o.outputTokens, costUsd + o.costUsd);
    }

    public static final Usage ZERO = new Usage(0, 0, 0);
}
