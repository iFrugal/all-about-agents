package dev.agentrel.app.harness;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import dev.agentrel.core.json.Json;
import dev.agentrel.core.model.Usage;
import dev.agentrel.harness.model.ChatMessage;
import dev.agentrel.harness.model.ModelClient;
import dev.agentrel.harness.model.ModelException;
import dev.agentrel.harness.model.ModelReply;
import dev.agentrel.harness.model.ModelRequest;
import dev.agentrel.harness.model.RequestedCall;
import dev.agentrel.harness.model.ToolSpec;

/**
 * A harness model backed by a Spring AI ChatModel (Anthropic, OpenAI or Azure OpenAI). Tools are declared to
 * the model but never executed by Spring AI: the chat model returns the tool calls, and the harness runs them
 * through the tool guard. The callbacks refuse to run as a second line of defence.
 */
public final class SpringAiModelClient implements ModelClient {

    private final String id;
    private final String model;
    private final ChatModel chat;

    public SpringAiModelClient(String id, String model, ChatModel chat) {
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
        var opts = ToolCallingChatOptions.builder().model(model).toolCallbacks(tools);
        if (req.temperature() != null) opts.temperature(req.temperature());
        if (req.maxTokens() != null) opts.maxTokens(req.maxTokens());
        ChatResponse resp;
        try {
            resp = chat.call(new Prompt(msgs, opts.build()));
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
        var u = resp.getMetadata() == null ? null : resp.getMetadata().getUsage();
        Usage usage = u == null ? Usage.ZERO : new Usage(nz(u.getPromptTokens()), nz(u.getCompletionTokens()), 0);
        String reported = resp.getMetadata() == null ? null : resp.getMetadata().getModel();
        return new ModelReply(out.getText(), calls, usage, reported, null);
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

    static ModelException classify(RuntimeException e) {
        String m = String.valueOf(e.getMessage()).toLowerCase();
        String cls = e.getClass().getSimpleName().toLowerCase();
        ModelException.Kind k;
        if (m.contains("429") || m.contains("rate limit") || m.contains("rate_limit")) k = ModelException.Kind.RATE_LIMITED;
        else if (cls.contains("timeout") || m.contains("timed out") || m.contains("timeout")) k = ModelException.Kind.TIMEOUT;
        else if (m.contains("401") || m.contains("403") || m.contains("api key") || m.contains("authentication")) k = ModelException.Kind.AUTH;
        else if (m.contains("content filter") || m.contains("content_filter") || m.contains("safety")) k = ModelException.Kind.CONTENT_FILTERED;
        else if (m.contains("400") || m.contains("invalid_request")) k = ModelException.Kind.BAD_REQUEST;
        else k = ModelException.Kind.UNAVAILABLE;
        return new ModelException(k, e.getClass().getSimpleName() + ": " + dev.agentrel.core.security.SecretRedactor.global().redact(String.valueOf(e.getMessage())));
    }
}
