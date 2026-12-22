package com.lazydevs.agents.providers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.StreamingChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.runtime.model.DeltaSink;
import com.lazydevs.agents.runtime.model.ModelClient;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ModelRequest;
import com.lazydevs.agents.runtime.model.RequestedCall;
import com.lazydevs.agents.runtime.model.ToolSpec;

/**
 * A harness model backed by a Spring AI ChatModel (Anthropic, OpenAI or Azure OpenAI). Tools are declared to
 * the model but never executed by Spring AI: the chat model returns the tool calls, and the harness runs them
 * through the tool guard. The callbacks refuse to run as a second line of defence.
 */
public final class SpringAiModelClient implements ModelClient {

    private final String id;
    private final String model;
    private final ChatModel chat;
    private final ProviderConfig.Price price;

    /** @param price what the model costs, or null when that is not configured; the cost is then unknown */
    public SpringAiModelClient(String id, String model, ChatModel chat, ProviderConfig.Price price) {
        this.price = price;
        this.id = id;
        this.model = model;
        this.chat = chat;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public ModelReply complete(ModelRequest req) throws ModelException {
        Prompt prompt = prompt(req);
        ChatResponse resp;
        try {
            resp = chat.call(prompt);
        } catch (RuntimeException e) {
            throw classify(e);
        }
        if (resp == null || resp.getResult() == null) {
            throw new ModelException(ModelException.Kind.UNAVAILABLE, "empty response");
        }
        AssistantMessage out = resp.getResult().getOutput();
        List<RequestedCall> calls = new ArrayList<>();
        for (AssistantMessage.ToolCall c : out.getToolCalls()) {
            calls.add(new RequestedCall(c.id(), c.name(), Json.parseLenient(c.arguments())));
        }
        return new ModelReply(out.getText(), calls, usage(resp), reported(resp), null);
    }

    /**
     * Streams through the provider when its chat model can stream, gathering text, tool calls and usage from the
     * chunks. Blocks the calling (virtual) thread until the reply is complete.
     */
    @Override
    public ModelReply stream(ModelRequest req, DeltaSink sink) throws ModelException {
        if (!(chat instanceof StreamingChatModel streaming)) {
            return ModelClient.super.stream(req, sink);
        }
        StringBuilder text = new StringBuilder();
        Map<String, RequestedCall> calls = new LinkedHashMap<>();
        Usage usage = Usage.unpriced(0, 0);
        String reported = null;
        Prompt prompt = prompt(req);
        try {
            for (ChatResponse chunk : streaming.stream(prompt).toIterable()) {
                if (chunk == null) continue;
                Usage u = usage(chunk);
                if (u.inputTokens() + u.outputTokens() > 0) usage = u;
                if (reported(chunk) != null) reported = reported(chunk);
                if (chunk.getResult() == null || chunk.getResult().getOutput() == null) continue;
                AssistantMessage out = chunk.getResult().getOutput();
                String t = out.getText();
                if (t != null && !t.isEmpty()) {
                    text.append(t);
                    sink.delta(t);
                }
                for (AssistantMessage.ToolCall c : out.getToolCalls()) {
                    if (c.name() == null || c.name().isBlank()) continue;
                    String key = c.id() == null || c.id().isBlank() ? c.name() + "#" + calls.size() : c.id();
                    calls.put(key, new RequestedCall(c.id(), c.name(), Json.parseLenient(c.arguments())));
                }
            }
        } catch (RuntimeException e) {
            throw classify(e);
        }
        return new ModelReply(text.toString(), new ArrayList<>(calls.values()), usage, reported, null);
    }

    private Prompt prompt(ModelRequest req) throws ModelException {
        List<Message> msgs = new ArrayList<>();
        Map<String, String> callNames = new HashMap<>();
        for (ChatMessage m : req.messages()) {
            switch (m.role()) {
                case ChatMessage.SYSTEM -> msgs.add(new SystemMessage(m.content()));
                case ChatMessage.USER -> msgs.add(new UserMessage(m.content()));
                case ChatMessage.ASSISTANT -> {
                    List<AssistantMessage.ToolCall> calls = new ArrayList<>();
                    for (RequestedCall c : m.toolCalls()) {
                        callNames.put(c.id(), c.name());
                        calls.add(new AssistantMessage.ToolCall(c.id(), "function", c.name(), Json.write(c.arguments())));
                    }
                    msgs.add(AssistantMessage.builder().content(m.content() == null ? "" : m.content()).toolCalls(calls).build());
                }
                case ChatMessage.TOOL -> msgs.add(ToolResponseMessage.builder()
                        .responses(List.of(new ToolResponseMessage.ToolResponse(m.toolCallId(), callNames.getOrDefault(m.toolCallId(), "tool"), m.content())))
                        .build());
                default -> throw new ModelException(ModelException.Kind.BAD_REQUEST, "unknown role " + m.role());
            }
        }
        List<ToolCallback> tools = req.tools().stream().map(SpringAiModelClient::declared).toList();
        try {
            var opts = com.lazydevs.agents.providers.ProviderRegistry.options(chat, req.temperature(), req.maxTokens(), tools, req.outputSchema(), req.reasoningEffort(), req.jsonMode());
            return new Prompt(msgs, opts);
        } catch (RuntimeException e) {
            throw classify(e);
        }
    }

    /** Tokens as the provider reports them. A reply without any still cost something, but how much is not known. */
    private Usage usage(ChatResponse resp) {
        var u = resp.getMetadata() == null ? null : resp.getMetadata().getUsage();
        long in = u == null ? 0 : nz(u.getPromptTokens()), out = u == null ? 0 : nz(u.getCompletionTokens());
        return price == null || in + out == 0 ? Usage.unpriced(in, out) : price.usage(in, out);
    }

    private static String reported(ChatResponse resp) {
        String m = resp.getMetadata() == null ? null : resp.getMetadata().getModel();
        return m == null || m.isBlank() ? null : m;
    }

    /** How long the provider asked to wait with a 429, from the OpenAI or Anthropic SDK's error, or null. */
    static java.time.Duration retryAfter(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            switch (t) {
                case com.openai.errors.OpenAIServiceException o -> {
                    return retryAfter(o.headers()::values);
                }
                case com.anthropic.errors.AnthropicServiceException a -> {
                    return retryAfter(a.headers()::values);
                }
                default -> { }
            }
        }
        return null;
    }

    /** From "retry-after-ms" (OpenAI and Azure; more exact) or "retry-after", in seconds or as an HTTP date. */
    static java.time.Duration retryAfter(java.util.function.Function<String, List<String>> headers) {
        java.time.Duration d = null;
        for (String name : List.of("retry-after-ms", "retry-after")) {
            for (String v : headers.apply(name)) {
                try {
                    d = java.time.Duration.ofMillis((long) Math.ceil(Double.parseDouble(v.strip()) * (name.endsWith("-ms") ? 1 : 1000)));
                } catch (NumberFormatException notANumber) {
                    try {
                        d = java.time.Duration.between(java.time.Instant.now(),
                                java.time.ZonedDateTime.parse(v.strip(), java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME));
                    } catch (java.time.DateTimeException neither) {
                        continue;
                    }
                }
                return d.isNegative() ? java.time.Duration.ZERO : d;
            }
        }
        return null;
    }

    /** The HTTP status in the provider SDK's error, or 0. */
    static int status(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof com.openai.errors.OpenAIServiceException o) return o.statusCode();
            if (t instanceof com.anthropic.errors.AnthropicServiceException a) return a.statusCode();
        }
        return 0;
    }

    private static long nz(Integer i) {
        return i == null ? 0 : i;
    }

    static ToolCallback declared(ToolSpec t) {
        ToolDefinition def = ToolDefinition.builder().name(t.name()).description(t.description()).inputSchema(Json.write(t.parameters())).build();
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return def;
            }

            @Override
            public String call(String input) {
                throw new IllegalStateException("tools run only through the harness tool guard");
            }
        };
    }

    /** An SDK may only say that the request failed, with the timeout as a cause. */
    private static boolean timedOut(Throwable cause) {
        for (Throwable t = cause; t != null; t = t.getCause()) {
            String m = String.valueOf(t.getMessage()).toLowerCase();
            if (t.getClass().getSimpleName().toLowerCase().contains("timeout") || m.contains("timed out") || m.contains("timeout")) return true;
        }
        return false;
    }

    static ModelException classify(RuntimeException e) {
        String m = String.valueOf(e.getMessage()).toLowerCase();
        String cls = e.getClass().getSimpleName().toLowerCase();
        int status = status(e);
        ModelException.Kind k;
        // A 429 for an account without credit does not pass by waiting.
        if (status == 429) k = m.contains("insufficient_quota") || m.contains("exceeded your current quota") ? ModelException.Kind.UNAVAILABLE : ModelException.Kind.RATE_LIMITED;
        else if (status == 401 || status == 403) k = ModelException.Kind.AUTH;
        else if (status == 408) k = ModelException.Kind.TIMEOUT;
        else if (m.contains("429") || m.contains("rate limit") || m.contains("rate_limit")) k = ModelException.Kind.RATE_LIMITED;
        else if (cls.contains("timeout") || m.contains("timed out") || m.contains("timeout") || timedOut(e.getCause())) k = ModelException.Kind.TIMEOUT;
        else if (m.contains("401") || m.contains("403") || m.contains("api key") || m.contains("authentication")) k = ModelException.Kind.AUTH;
        else if (m.contains("content filter") || m.contains("content_filter") || m.contains("safety")) k = ModelException.Kind.CONTENT_FILTERED;
        else if (m.contains("400") || m.contains("invalid_request")) k = ModelException.Kind.BAD_REQUEST;
        else k = ModelException.Kind.UNAVAILABLE;
        return new ModelException(k, e.getClass().getSimpleName() + ": " + com.lazydevs.agents.eval.security.SecretRedactor.global().redact(String.valueOf(e.getMessage())),
                k == ModelException.Kind.RATE_LIMITED ? retryAfter(e) : null);
    }
}
