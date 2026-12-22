package com.lazydevs.agents.runtime.api;

import java.util.List;

import com.lazydevs.agents.runtime.model.ChatMessage;
import tools.jackson.databind.JsonNode;

/**
 * Code that runs around an API-mode agent's model call, for the agents that name it in {@code hooks}. Use it to add
 * context the caller cannot send, to check a request against business rules, or to post-process the output. Declare
 * a bean of this type to plug one in.
 *
 * <p>{@link #before} runs once, before the first model call (not again for schema repairs). {@link #after} runs on
 * the parsed output, which is then validated against the schema again, so a hook cannot return output that breaks
 * the agent's contract. Throw {@link Rejected} to refuse the request with a message the caller sees; any other
 * exception is a server error.
 */
public interface ApiAgentHook {

    /** The name agents use to pick this hook: lowercase letters, digits and '-'. */
    String name();

    /** {@code tenant} and the agent's spec are fixed by the platform; {@code request} is what the caller sent. */
    record Context(String tenant, ApiAgentSpec agent, ApiAgent.Request request) {}

    /** Returns the messages to send, which may be changed. They are the system message, any prior turns and the user message. */
    default List<ChatMessage> before(Context ctx, List<ChatMessage> messages) {
        return messages;
    }

    /** Returns the output to validate and send back. {@code output} is null when the reply was not valid JSON. */
    default JsonNode after(Context ctx, JsonNode output) {
        return output;
    }

    /** Refuses the request. The message is returned to the caller, so it must not carry secrets. */
    final class Rejected extends RuntimeException {
        public Rejected(String message) {
            super(message);
        }
    }
}
