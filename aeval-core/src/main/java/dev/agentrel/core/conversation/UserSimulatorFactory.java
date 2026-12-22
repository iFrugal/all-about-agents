package dev.agentrel.core.conversation;

import dev.agentrel.core.judge.JudgeGateway;
import tools.jackson.databind.JsonNode;

/**
 * Builds the simulated user named by a conversation target's {@code options.user} ("scripted", "llm", or a plugin's
 * name). Register more as Spring beans or through ServiceLoader.
 */
public interface UserSimulatorFactory {

    String name();

    /**
     * @param options the conversation target's options
     * @param judge   the (cached) model gateway, for simulators that call a model
     */
    UserSimulator create(JsonNode options, JudgeGateway judge);

    UserSimulatorFactory SCRIPTED = new UserSimulatorFactory() {
        @Override public String name() { return "scripted"; }
        @Override public UserSimulator create(JsonNode options, JudgeGateway judge) { return new ScriptedUser(); }
    };

    UserSimulatorFactory LLM = new UserSimulatorFactory() {
        @Override public String name() { return "llm"; }
        @Override public UserSimulator create(JsonNode options, JudgeGateway judge) {
            return new LlmUser(judge, dev.agentrel.core.json.Json.MAPPER.treeToValue(options.path("userModel"), dev.agentrel.core.config.JudgeSpec.class));
        }
    };
}
