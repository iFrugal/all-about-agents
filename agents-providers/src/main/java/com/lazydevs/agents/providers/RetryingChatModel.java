package com.lazydevs.agents.providers;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

import reactor.core.publisher.Flux;

/**
 * Sends a call again after a dropped connection or a server error, up to {@link ProviderConfig#retries} times. The
 * provider SDKs can do this too, but they also retry a 429: they sleep for its Retry-After inside the call, where it
 * holds a slot, delays the fallback to another model and cannot be seen or stopped. So their retries are off, and a 429
 * goes straight to the router, which decides what to do about it.
 */
final class RetryingChatModel implements ChatModel {

    private final ChatModel delegate;
    private final int retries;

    RetryingChatModel(ChatModel delegate, int retries) {
        this.delegate = delegate;
        this.retries = retries;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        for (int attempt = 0; ; attempt++) {
            try {
                return delegate.call(prompt);
            } catch (RuntimeException e) {
                if (attempt >= retries || !transientFailure(e)) throw e;
                try {
                    Thread.sleep(delay(attempt));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return Flux.defer(() -> stream(prompt, 0));
    }

    private Flux<ChatResponse> stream(Prompt prompt, int attempt) {
        AtomicBoolean emitted = new AtomicBoolean();
        // Text the caller already has cannot be taken back, so a stream that started is never restarted here.
        return delegate.stream(prompt).doOnNext(r -> emitted.set(true)).onErrorResume(e ->
                emitted.get() || attempt >= retries || !transientFailure(e) ? Flux.error(e)
                        : Flux.defer(() -> stream(prompt, attempt + 1)).delaySubscription(delay(attempt)));
    }

    @Override
    public ChatOptions getOptions() {
        return delegate.getOptions();
    }

    private static Duration delay(int attempt) {
        return Duration.ofMillis(500L << Math.min(attempt, 4));
    }

    private static boolean transientFailure(Throwable e) {
        int status = SpringAiModelClient.status(e);
        if (status != 0) return status == 408 || status == 409 || status >= 500;
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.io.IOException || t instanceof com.openai.errors.OpenAIIoException || t instanceof com.openai.errors.OpenAIRetryableException
                    || t instanceof com.anthropic.errors.AnthropicIoException || t instanceof com.anthropic.errors.AnthropicRetryableException) return true;
        }
        return false;
    }
}
