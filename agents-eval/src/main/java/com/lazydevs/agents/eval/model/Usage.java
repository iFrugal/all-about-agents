package com.lazydevs.agents.eval.model;

public record Usage(long inputTokens, long outputTokens, double costUsd) {
    public static final Usage ZERO = new Usage(0, 0, 0);
}
