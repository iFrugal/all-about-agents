package dev.agentrel.app.judge;

import java.util.List;

import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import dev.agentrel.core.judge.JudgeGateway;
import dev.agentrel.core.judge.JudgeRequest;
import dev.agentrel.core.judge.JudgeResponse;
import dev.agentrel.core.judge.OfflineJudge;

/**
 * Judge calls through Spring AI. The model id is pinned per request and the provider-reported model is
 * captured, so a judge that changes behind its name shows up in drift attribution.
 */
@Component
public class SpringAiJudgeGateway implements JudgeGateway {

    private final ObjectProvider<AnthropicChatModel> anthropic;
    private final ObjectProvider<OpenAiChatModel> openai;
    private final OfflineJudge offline = new OfflineJudge();

    public SpringAiJudgeGateway(ObjectProvider<AnthropicChatModel> anthropic, ObjectProvider<OpenAiChatModel> openai) {
        this.anthropic = anthropic;
        this.openai = openai;
    }

    @Override
    public JudgeResponse complete(JudgeRequest req) {
        String provider = req.judge().provider() == null ? "offline" : req.judge().provider();
        ChatModel model = switch (provider) {
            case "offline" -> null;
            case "anthropic" -> require(anthropic.getIfAvailable(), "ANTHROPIC_API_KEY");
            case "openai" -> require(openai.getIfAvailable(), "OPENAI_API_KEY");
            default -> throw new IllegalArgumentException("unknown judge provider '" + provider + "'");
        };
        if (model == null) {
            return offline.complete(req);
        }
        ChatOptions options = ChatOptions.builder()
                .model(req.judge().model())
                .temperature(req.judge().temperatureOrDefault())
                .maxTokens(req.judge().maxTokensOrDefault())
                .build();
        ChatResponse resp = model.call(new Prompt(List.of(new SystemMessage(req.system()), new UserMessage(req.prompt())), options));
        String text = resp.getResult() == null ? "" : resp.getResult().getOutput().getText();
        String reported = resp.getMetadata() == null ? null : resp.getMetadata().getModel();
        return new JudgeResponse(text, reported, false);
    }

    private static ChatModel require(ChatModel m, String envVar) {
        if (m == null || "not-set".equals(System.getenv().getOrDefault(envVar, "not-set"))) {
            throw new IllegalStateException("judge provider needs " + envVar + " in the environment");
        }
        return m;
    }
}
