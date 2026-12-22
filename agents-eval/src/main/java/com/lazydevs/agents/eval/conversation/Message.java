package com.lazydevs.agents.eval.conversation;

public record Message(String role, String text) {
    public static final String USER = "user";
    public static final String AGENT = "assistant";
}
