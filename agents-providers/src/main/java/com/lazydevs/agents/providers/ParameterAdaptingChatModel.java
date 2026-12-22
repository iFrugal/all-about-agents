package com.lazydevs.agents.providers;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

import com.openai.errors.OpenAIInvalidDataException;
import com.openai.errors.OpenAIServiceException;

import reactor.core.publisher.Flux;

/**
 * Lets callers set maxTokens and temperature on any OpenAI-protocol model. Newer models reject "max_tokens" (they
 * take "max_completion_tokens") and any temperature but their default. Which ones do cannot be told from the
 * name, because an Azure deployment name is arbitrary, so this learns it from the provider's own 400: the request
 * is adapted and sent again, and the model is remembered so later calls are right the first time.
 *
 * <p>Requests change only after such a rejection. Each parameter is adapted at most once per call, because the
 * adapted request no longer carries it. Every other error propagates untouched.
 */
final class ParameterAdaptingChatModel implements ChatModel {

    private static final Logger log = LoggerFactory.getLogger(ParameterAdaptingChatModel.class);

    /** What OpenAI and Azure put in "code" when the model does not take a parameter, or not that value of it. */
    private static final Set<String> UNSUPPORTED = Set.of("unsupported_parameter", "unsupported_value");

    private final String id;
    private final ChatModel delegate;
    private final AtomicBoolean useMaxCompletionTokens = new AtomicBoolean();
    private final AtomicBoolean dropTemperature = new AtomicBoolean();

    /** @param id the "provider:model" to name in the log */
    ParameterAdaptingChatModel(String id, ChatModel delegate) {
        this.id = id;
        this.delegate = delegate;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        Prompt attempt = withLearned(prompt);
        while (true) {
            try {
                return delegate.call(attempt);
            } catch (RuntimeException e) {
                Prompt adapted = adapt(attempt, e);
                if (adapted == null) throw e;
                attempt = adapted;
            }
        }
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return Flux.defer(() -> attemptStream(withLearned(prompt)));
    }

    private Flux<ChatResponse> attemptStream(Prompt attempt) {
        AtomicBoolean emitted = new AtomicBoolean();
        return delegate.stream(attempt).doOnNext(r -> emitted.set(true)).onErrorResume(e -> {
            // Text the caller already has cannot be taken back, so a stream that started is never restarted.
            Prompt adapted = emitted.get() ? null : adapt(attempt, e);
            return adapted == null ? Flux.error(e) : attemptStream(adapted);
        });
    }

    @Override
    public ChatOptions getOptions() {
        return delegate.getOptions();
    }

    private Prompt withLearned(Prompt prompt) {
        OpenAiChatOptions options = options(prompt);
        if (options == null) return prompt;
        boolean tokens = useMaxCompletionTokens.get() && options.getMaxTokens() != null;
        boolean temperature = dropTemperature.get() && options.getTemperature() != null;
        return tokens || temperature ? rewrite(prompt, options, tokens, temperature) : prompt;
    }

    /**
     * The request without the parameter this error rejects, or null when the error is about something else. Decided
     * from what was sent, not from what is remembered: a concurrent call may have learned it in the meantime.
     */
    private Prompt adapt(Prompt sent, Throwable error) {
        OpenAiChatOptions options = options(sent);
        if (options == null) return null;
        if (options.getMaxTokens() != null && rejects(error, "max_tokens")) {
            if (useMaxCompletionTokens.compareAndSet(false, true)) {
                log.warn("Model {} does not support max_tokens; sending max_completion_tokens from now on. "
                        + "That limit also counts the model's hidden reasoning tokens.", id);
            }
            return rewrite(sent, options, true, false);
        }
        if (options.getTemperature() != null && rejects(error, "temperature")) {
            if (dropTemperature.compareAndSet(false, true)) {
                log.warn("Model {} does not support temperature {}; the configured temperature is ignored from now on and the model's default applies. "
                        + "Answers, including judge scores, are not reproducible at a fixed temperature on this model.", id, options.getTemperature());
            }
            return rewrite(sent, options, false, true);
        }
        return null;
    }

    /** The options that will be sent: the prompt's own, or the model's when it has none. */
    private OpenAiChatOptions options(Prompt prompt) {
        ChatOptions o = prompt.getOptions() == null ? delegate.getOptions() : prompt.getOptions();
        return o instanceof OpenAiChatOptions openAi ? openAi : null;
    }

    private static Prompt rewrite(Prompt prompt, OpenAiChatOptions options, boolean moveMaxTokens, boolean dropTemperature) {
        var b = options.mutate();
        if (moveMaxTokens) {
            b.maxTokens(null); // First: the builder warns when both are set.
            b.maxCompletionTokens(options.getMaxTokens());
        }
        if (dropTemperature) b.temperature(null);
        return prompt.mutate().chatOptions(b.build()).build();
    }

    private static boolean rejects(Throwable error, String parameter) {
        // Streams wrap the provider's error in a CompletionException.
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof OpenAIServiceException e) {
                if (e.statusCode() != 400) return false;
                String param = field(e::param), code = field(e::code);
                if (param != null && !param.equals(parameter)) return false;
                if (param != null && UNSUPPORTED.contains(code)) return true;
                // Gateways in front of a provider often keep only the message.
                return Pattern.compile("unsupported (parameter|value): ['\"`]?" + parameter + "\\b", Pattern.CASE_INSENSITIVE)
                        .matcher(String.valueOf(e.getMessage())).find();
            }
        }
        return false;
    }

    /** A field of the error body, or null when it is absent, blank or not text (some servers send a number as code). */
    private static String field(Supplier<Optional<String>> f) {
        try {
            return f.get().filter(s -> !s.isBlank()).orElse(null);
        } catch (OpenAIInvalidDataException e) {
            return null;
        }
    }
}
