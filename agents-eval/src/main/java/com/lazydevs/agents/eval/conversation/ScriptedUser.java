package com.lazydevs.agents.eval.conversation;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;

/**
 * Deterministic user from the case: {@code turns} is a list of {say, when?, otherwise?}, or of plain strings, which are
 * short for {say}. A turn with {@code when}
 * is sent only once the agent's last message matches that regex (for example, after the agent asks for an
 * email); until then the user sends {@code otherwise} as a nudge, or ends the session if there is none. Nudges
 * do not advance the script. Reproducible and free to run.
 */
public final class ScriptedUser implements UserSimulator {

    @Override
    public Optional<String> next(JsonNode scenario, List<Message> history) {
        JsonNode turns = scenario.path("turns");
        int idx = 0;
        for (Message m : history) {
            if (Message.USER.equals(m.role()) && idx < turns.size() && m.text().equals(say(turns, idx))) {
                idx++;
            }
        }
        if (idx >= turns.size()) {
            return Optional.empty();
        }
        JsonNode turn = turns.get(idx);
        String when = turn.path("when").asString(null);
        if (when != null) {
            String lastAgent = history.isEmpty() ? "" : history.get(history.size() - 1).text();
            if (!Pattern.compile(when, Pattern.CASE_INSENSITIVE).matcher(lastAgent).find()) {
                return Optional.ofNullable(turn.path("otherwise").asString(null));
            }
        }
        return Optional.of(say(turns, idx));
    }

    private static String say(JsonNode turns, int idx) {
        JsonNode turn = turns.get(idx);
        JsonNode say = turn.isObject() ? turn.path("say") : turn;
        if (!say.isValueNode() || say.isNull()) {
            throw new IllegalArgumentException("scripted turn " + (idx + 1) + " has nothing to say: write a string or {\"say\": \"...\"}");
        }
        return say.asString();
    }
}
