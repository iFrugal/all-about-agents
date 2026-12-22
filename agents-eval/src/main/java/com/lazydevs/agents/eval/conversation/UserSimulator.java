package com.lazydevs.agents.eval.conversation;

import java.util.List;
import java.util.Optional;

import tools.jackson.databind.JsonNode;

/** Plays the user: given the scenario and the conversation so far, the next user message, or empty when done. */
public interface UserSimulator {
    Optional<String> next(JsonNode scenario, List<Message> history);
}
