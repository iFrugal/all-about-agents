package com.lazydevs.agents.eval.judge;

import com.lazydevs.agents.eval.config.JudgeSpec;
import tools.jackson.databind.JsonNode;

/**
 * One call to a judge model. {@code hints} carries structured criteria (required and forbidden phrases)
 * that the offline judge uses; real models read the prompt.
 */
public record JudgeRequest(JudgeSpec judge, String system, String prompt, String promptVersion, JsonNode hints) {
    public String cacheKey() {
        return com.lazydevs.agents.eval.json.Json.sha256(judge.id() + "|" + judge.temperatureOrDefault() + "|"
                + promptVersion + "|" + system + "|" + prompt);
    }
}
