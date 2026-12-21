package dev.agentrel.core.conversation;

import java.util.List;

import dev.agentrel.core.target.TargetResponse;

/** An agent that takes the conversation so far and returns its next turn (text, tool calls, state). */
@FunctionalInterface
public interface ConversationalAgent {
    TargetResponse respond(List<Message> history) throws Exception;
}
