package com.lazydevs.agents.providers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

import com.openai.core.http.Headers;
import com.openai.errors.BadRequestException;
import com.openai.models.ErrorObject;

import reactor.core.publisher.Flux;

/** What cannot be shown over HTTP; the wire behaviour is covered in {@link ProviderRegistryTest}. */
class ParameterAdaptingChatModelTest {

    @Test
    void aStreamThatAlreadyEmittedIsNotRestarted() {
        var rejection = BadRequestException.builder().headers(Headers.builder().build()).error(ErrorObject.builder()
                .message("Unsupported parameter: 'max_tokens' is not supported with this model.").type("invalid_request_error")
                .param("max_tokens").code("unsupported_parameter").build()).build();
        var subscriptions = new AtomicInteger();
        ChatModel broken = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                throw rejection;
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                subscriptions.incrementAndGet();
                return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("partial"))))).concatWith(Flux.error(rejection));
            }

            @Override
            public ChatOptions getOptions() {
                return OpenAiChatOptions.builder().model("m").build();
            }
        };
        var model = new ParameterAdaptingChatModel("p:m", broken);
        var prompt = new Prompt("hi", OpenAiChatOptions.builder().model("m").maxTokens(10).build());
        List<String> got = new ArrayList<>();
        assertThatThrownBy(() -> model.stream(prompt).doOnNext(r -> got.add(r.getResult().getOutput().getText())).blockLast()).isSameAs(rejection);
        assertThat(got).containsExactly("partial");
        assertThat(subscriptions).hasValue(1);
    }
}
