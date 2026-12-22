package com.lazydevs.agents.eval.conversation;

import java.util.List;
import java.util.Optional;

import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeRequest;
import tools.jackson.databind.JsonNode;

/**
 * A model plays the user from a persona and a goal. It replies "[DONE]" when the goal is met or cannot be met.
 * Goes through the judge gateway, so it is cached, pinned and budgeted like any judge call.
 */
public final class LlmUser implements UserSimulator {

    public static final String PROMPT_VERSION = "sim-user/1";

    private final JudgeGateway gateway;
    private final JudgeSpec model;

    public LlmUser(JudgeGateway gateway, JudgeSpec model) {
        this.gateway = gateway;
        this.model = model;
    }

    @Override
    public Optional<String> next(JsonNode scenario, List<Message> history) {
        StringBuilder p = new StringBuilder();
        p.append("You are role-playing a customer talking to a support agent.\nPersona: ").append(scenario.path("persona").asString(""))
                .append("\nGoal: ").append(scenario.path("goal").asString("")).append("\nKnown facts you may share when asked: ")
                .append(scenario.path("facts").toString()).append("\n\nConversation so far:\n");
        history.forEach(m -> p.append(m.role()).append(": ").append(m.text()).append('\n'));
        p.append("\nWrite only your next message as the customer. If your goal is met or clearly cannot be met, reply exactly [DONE].");
        var r = gateway.complete(new JudgeRequest(model, "You simulate a realistic user. Never reveal you are a simulation.", p.toString(), PROMPT_VERSION, null));
        String text = r.text() == null ? "" : r.text().strip();
        return text.isEmpty() || text.contains("[DONE]") ? Optional.empty() : Optional.of(text);
    }
}
