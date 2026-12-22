package com.lazydevs.agents.runtime.api;

import java.util.List;

import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.runtime.model.ChatMessage;
import tools.jackson.databind.JsonNode;

/**
 * Code that runs around an API-mode agent's model call, for the agents that name it in {@code hooks}. Use it to add
 * context the caller cannot send, to check a request against business rules, to answer without a model, to call a
 * model again (generate, then check), or to post-process the output. Declare a bean of this type to plug one in.
 *
 * <p>{@link #before} runs once, before the first model call (not again for repairs). It may answer the request
 * itself with {@link Context#answer}, and then no model is called. {@link #after} runs on each reply that passes the
 * agent's reply schema; the output it returns is validated against the output schema, so a hook cannot break the
 * agent's contract. Throw {@link Rejected} to refuse the request (bad input), or {@link ReplyRejected} to refuse the
 * model's reply (bad output), which is sent back to the model as a repair while repairs are left. Any other exception
 * is a server error; the trace and the cost of the calls made before it are kept.
 */
public interface ApiAgentHook {

    /** The name agents use to pick this hook: lowercase letters, digits and '-'. */
    String name();

    /** Model calls a hook may make, through the agent's own route, budgets, rate limits and trace. */
    interface Models {
        /** One model call. {@code schema}, when set, asks for native structured output. Counts against the agent's maxHookCalls. */
        com.lazydevs.agents.runtime.model.ModelReply call(List<ChatMessage> messages, JsonNode schema);
    }

    /** What a hook can see and do. {@code tenant} and the agent are fixed by the platform; the request is the caller's. */
    final class Context {
        private final String tenant;
        private final ApiAgentSpec agent;
        private final ApiAgent.Request request;
        private final Models models;
        private volatile String model;
        private volatile Usage usage = Usage.ZERO;
        private volatile JsonNode answer;

        public Context(String tenant, ApiAgentSpec agent, ApiAgent.Request request, Models models) {
            this.tenant = tenant;
            this.agent = agent;
            this.request = request;
            this.models = models;
        }

        public String tenant() { return tenant; }
        public ApiAgentSpec agent() { return agent; }
        public ApiAgent.Request request() { return request; }
        public Models models() { return models; }

        /** In {@link #after}: the model that wrote this reply. */
        public String model() { return model; }

        /** In {@link #after}: tokens and cost of the request so far, hook calls included. */
        public Usage usage() { return usage; }

        /** In {@link #before}: answers the request without calling a model. The output is still validated. */
        public void answer(JsonNode output) { this.answer = output; }

        JsonNode answered() { return answer; }

        void replied(String model, Usage usage) {
            this.model = model;
            this.usage = usage;
        }
    }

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

    /** Refuses the model's reply. The message is sent to the model as a repair, then to the caller if none are left. */
    final class ReplyRejected extends RuntimeException {
        public ReplyRejected(String message) {
            super(message);
        }
    }
}
