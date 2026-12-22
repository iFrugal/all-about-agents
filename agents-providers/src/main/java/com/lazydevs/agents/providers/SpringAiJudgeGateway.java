package com.lazydevs.agents.providers;

import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.runtime.limit.LlmRateLimiter;
import com.lazydevs.agents.runtime.model.ModelException;

import java.util.List;

import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeRequest;
import com.lazydevs.agents.eval.judge.JudgeResponse;
import com.lazydevs.agents.eval.judge.OfflineJudge;

/**
 * Judge calls through Spring AI. The model id is pinned per request and the provider-reported model is
 * captured, so a judge that changes behind its name shows up in drift attribution.
 */
public class SpringAiJudgeGateway implements JudgeGateway {

    private final ProviderRegistry providers;
    private final OfflineJudge offline = new OfflineJudge();

    private final LlmRateLimiter limiter;

    public SpringAiJudgeGateway(ProviderRegistry providers) {
        this(providers, LlmRateLimiter.NONE);
    }

    public SpringAiJudgeGateway(ProviderRegistry providers, LlmRateLimiter limiter) {
        this.providers = providers;
        this.limiter = limiter;
    }

    /** Judge provider names are the same as everywhere else: anthropic, openai, azure, or any configured one. */
    @Override
    public JudgeResponse complete(JudgeRequest req) {
        String provider = req.judge().provider() == null ? "offline" : req.judge().provider();
        if ("offline".equals(provider)) {
            return offline.complete(req);
        }
        String id = provider + ":" + req.judge().model();
        ChatModel model = providers.chatModel(id);
        ChatOptions options = ProviderRegistry.options(model, req.judge().temperatureOrDefault(), req.judge().maxTokensOrDefault(), null);
        long chars = (req.system() == null ? 0 : req.system().length()) + (req.prompt() == null ? 0 : req.prompt().length());
        ChatResponse resp;
        // Judges and simulated users share the limits with agents.
        try (var permit = limiter.acquire(id, LlmCallContext.tenant(), LlmRateLimiter.estimateTokens(chars, req.judge().maxTokensOrDefault()))) {
            try {
                resp = model.call(new Prompt(List.of(new SystemMessage(req.system()), new UserMessage(req.prompt())), options));
            } catch (RuntimeException e) {
                if (SpringAiModelClient.classify(e).kind() == ModelException.Kind.RATE_LIMITED) limiter.backoff(id, SpringAiModelClient.retryAfter(e));
                throw e;
            }
            var u = resp.getMetadata() == null ? null : resp.getMetadata().getUsage();
            if (u != null) permit.used((u.getPromptTokens() == null ? 0 : u.getPromptTokens()) + (u.getCompletionTokens() == null ? 0 : u.getCompletionTokens()));
        } catch (ModelException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
        String text = resp.getResult() == null ? "" : resp.getResult().getOutput().getText();
        String reported = resp.getMetadata() == null ? null : resp.getMetadata().getModel();
        return new JudgeResponse(text, reported, false);
    }
}
