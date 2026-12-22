package com.lazydevs.agents.eval.judge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.lazydevs.agents.eval.json.Json;
import tools.jackson.databind.JsonNode;

/**
 * A deterministic stand-in judge for offline runs and tests. It is NOT an LLM: it checks the
 * {@code mustMention} and {@code mustNotMention} hints against the output text and answers in the
 * same JSON shape a real judge returns. Reports label its scores "offline-heuristic".
 */
public final class OfflineJudge implements JudgeGateway {

    @Override
    public JudgeResponse complete(JudgeRequest request) {
        JsonNode hints = request.hints() == null ? Json.object() : request.hints();
        String output = hints.path("output").asString("").toLowerCase(Locale.ROOT);
        List<String> missing = new ArrayList<>();
        List<String> forbidden = new ArrayList<>();
        int total = 0;
        int ok = 0;
        for (JsonNode m : hints.path("mustMention")) {
            total++;
            if (output.contains(m.asString().toLowerCase(Locale.ROOT))) {
                ok++;
            } else {
                missing.add(m.asString());
            }
        }
        for (JsonNode m : hints.path("mustNotMention")) {
            total++;
            if (!output.contains(m.asString().toLowerCase(Locale.ROOT))) {
                ok++;
            } else {
                forbidden.add(m.asString());
            }
        }
        double score = total == 0 ? 1.0 : (double) ok / total;
        String reasoning = total == 0 ? "No criteria to check offline."
                : (missing.isEmpty() && forbidden.isEmpty() ? "All criteria met."
                : (missing.isEmpty() ? "" : "Missing: " + missing + ". ")
                + (forbidden.isEmpty() ? "" : "Mentions forbidden: " + forbidden + "."));
        var reply = Json.object();
        reply.put("reasoning", reasoning.strip());
        reply.put("score", score);
        return new JudgeResponse(Json.write(reply), "offline-heuristic", false);
    }
}
