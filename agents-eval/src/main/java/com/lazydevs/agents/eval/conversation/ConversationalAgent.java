package com.lazydevs.agents.eval.conversation;

import java.util.List;

import com.lazydevs.agents.eval.target.TargetResponse;

/** An agent that takes the conversation so far and returns its next turn (text, tool calls, state). */
@FunctionalInterface
public interface ConversationalAgent {
    TargetResponse respond(List<Message> history) throws Exception;
}
