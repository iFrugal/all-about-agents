package com.lazydevs.agents.server.judge;

import java.util.List;

import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.providers.ProviderRegistry;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeRequest;
import com.lazydevs.agents.eval.judge.JudgeResponse;
import com.lazydevs.agents.eval.judge.OfflineJudge;

/**
 * Judge calls through Spring AI. The model id is pinned per request and the provider-reported model is
 * captured, so a judge that changes behind its name shows up in drift attribution.
 */
@Component
public class SpringAiJudgeGateway implements JudgeGateway {

    private final ProviderRegistry providers;
    private final OfflineJudge offline = new OfflineJudge();

    public SpringAiJudgeGateway(ProviderRegistry providers) {
        this.providers = providers;
    }

    /** Judge provider names are the same as everywhere else: anthropic, openai, azure, or any configured one. */
    @Override
    public JudgeResponse complete(JudgeRequest req) {
        String provider = req.judge().provider() == null ? "offline" : req.judge().provider();
        if ("offline".equals(provider)) {
            return offline.complete(req);
        }
        ChatModel model = providers.chatModel(provider + ":" + req.judge().model());
        ChatOptions options = ProviderRegistry.options(model, req.judge().temperatureOrDefault(), req.judge().maxTokensOrDefault(), null);
        ChatResponse resp = model.call(new Prompt(List.of(new SystemMessage(req.system()), new UserMessage(req.prompt())), options));
        String text = resp.getResult() == null ? "" : resp.getResult().getOutput().getText();
        String reported = resp.getMetadata() == null ? null : resp.getMetadata().getModel();
        return new JudgeResponse(text, reported, false);
    }
}
