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
 * is a server error; the trace and the cost of the calls made before it are kept. {@link #recover} sees a reply that
 * failed the reply schema (or was not JSON at all) and may return a fixed one instead of a repair round trip.
 *
 * <p>A hook's own model call that fails throws {@link ModelCallFailed}, which says whether the provider refused the
 * prompt, was rate-limiting or was down. A hook may catch it and carry on; uncaught, it fails the request the same way
 * the agent's own call would.
 */
public interface ApiAgentHook {

    /** The name agents use to pick this hook: lowercase letters, digits and '-'. */
    String name();

    /** Model calls a hook may make, through the agent's budgets, rate limits and trace. */
    interface Models {
        /** One model call on the agent's route and settings. {@code schema}, when set, asks for native structured output. Counts against maxHookCalls. */
        default com.lazydevs.agents.runtime.model.ModelReply call(List<ChatMessage> messages, JsonNode schema) {
            return call(messages, schema, CallOptions.DEFAULTS);
        }

        /** One model call with its own settings; what {@code options} leaves null comes from the agent. */
        com.lazydevs.agents.runtime.model.ModelReply call(List<ChatMessage> messages, JsonNode schema, CallOptions options);
    }

    /**
     * Settings for one hook model call. {@code models} replaces the agent's route with these models in order (they must
     * be configured on the server). {@code timeout} stops waiting after that long and fails the call as unavailable.
     * {@code jsonMode} asks for plain JSON when there is no schema.
     */
    record CallOptions(Integer maxTokens, Double temperature, String reasoningEffort, java.time.Duration timeout, List<String> models,
                       boolean jsonMode) {
        public static final CallOptions DEFAULTS = new CallOptions(null, null, null, null, null, false);

        public CallOptions {
            models = models == null ? List.of() : List.copyOf(models);
            if (timeout != null && (timeout.isNegative() || timeout.isZero())) throw new IllegalArgumentException("timeout must be positive");
        }
    }

    /** A hook's model call found no model to answer it. */
    final class ModelCallFailed extends RuntimeException {
        private final ApiAgent.Failure failure;
        private final List<com.lazydevs.agents.runtime.router.ModelRouter.Attempt> attempts;

        public ModelCallFailed(String message, ApiAgent.Failure failure, List<com.lazydevs.agents.runtime.router.ModelRouter.Attempt> attempts) {
            super(message);
            this.failure = failure;
            this.attempts = List.copyOf(attempts);
        }

        /** RATE_LIMITED, UNAVAILABLE (down or timed out) or REJECTED (the provider refused the request). */
        public ApiAgent.Failure failure() { return failure; }

        /** Each model tried, with its outcome (ok, rate_limited, timeout, unavailable, bad_request, auth, content_filtered, ...). */
        public List<com.lazydevs.agents.runtime.router.ModelRouter.Attempt> attempts() { return attempts; }

        /** Whether a provider's content filter refused the prompt or the reply. */
        public boolean contentFiltered() {
            return attempts.stream().anyMatch(a -> "content_filtered".equals(a.outcome()));
        }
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

    /** Returns the output to validate and send back. Runs only on replies that meet the reply schema. */
    default JsonNode after(Context ctx, JsonNode output) {
        return output;
    }

    /**
     * Runs when a reply fails the reply schema: {@code text} is what the model wrote, {@code parsed} its JSON or null when
     * it is not JSON, {@code errors} why it failed. Return a reply to use instead (it is checked against the reply schema
     * and then goes through {@link #after}), or null to leave it to the next hook and then to a repair.
     */
    default JsonNode recover(Context ctx, String text, JsonNode parsed, List<String> errors) {
        return null;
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
