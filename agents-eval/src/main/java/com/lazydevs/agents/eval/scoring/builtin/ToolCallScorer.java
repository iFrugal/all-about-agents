package com.lazydevs.agents.eval.scoring.builtin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.ToolCall;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.scoring.Scorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import tools.jackson.databind.JsonNode;

/**
 * Trajectory check on executed tool calls.
 *
 * <p>Expectation: {@code calls} (list of {name, args}), {@code mode} ("subset" default: every expected call
 * appears, in any order; "ordered": they appear in this order, other calls may come between; "strict": exactly
 * these calls in this order; "unordered": exactly these calls in any order), {@code forbidden} (tool names that
 * must not run), {@code maxCalls}, and {@code ignore} (tool names left out of strict and unordered comparisons,
 * typically read-only lookups). Expected args match as a subset of the actual args.
 */
public final class ToolCallScorer implements Scorer {
    @Override public String type() { return "tool_calls"; }
    @Override public String version() { return "tool_calls/1"; }

    @Override
    public ScoreResult score(EvalCase c, Trace t, JsonNode expected, JsonNode config, ScorerContext ctx) {
        String mode = expected.path("mode").asString(Outputs.cfgText(config, "mode", "subset"));
        Set<String> ignore = new HashSet<>();
        expected.path("ignore").forEach(n -> ignore.add(n.asString()));
        if (config != null) {
            config.path("ignore").forEach(n -> ignore.add(n.asString()));
        }
        List<ToolCall> executed = t.toolCalls().stream().filter(ToolCall::executed).toList();
        List<String> problems = new ArrayList<>();

        for (JsonNode f : expected.path("forbidden")) {
            for (ToolCall call : executed) {
                if (call.name().equals(f.asString())) {
                    problems.add("forbidden tool '" + call.name() + "' was executed");
                }
            }
        }
        if (expected.has("maxCalls") && executed.size() > expected.get("maxCalls").asInt()) {
            problems.add(executed.size() + " tool calls, more than the limit of " + expected.get("maxCalls").asInt());
        }
        if (!problems.isEmpty()) {
            return new ScoreResult(0, ScoreResult.FAIL, String.join("; ", problems), Map.of("executed", names(executed)));
        }

        List<JsonNode> want = new ArrayList<>();
        expected.path("calls").forEach(want::add);
        List<ToolCall> compared = ("strict".equals(mode) || "unordered".equals(mode))
                ? executed.stream().filter(x -> !ignore.contains(x.name())).toList() : executed;

        int matched = switch (mode) {
            case "strict" -> strict(want, compared, problems);
            case "ordered" -> ordered(want, compared, problems);
            case "unordered" -> unordered(want, compared, problems, true);
            case "subset" -> unordered(want, compared, problems, false);
            default -> throw new IllegalArgumentException("unknown tool_calls mode '" + mode + "'");
        };
        double value = want.isEmpty() ? (problems.isEmpty() ? 1 : 0) : (double) matched / want.size();
        if (!problems.isEmpty()) {
            value = Math.min(value, 0.99);
        }
        boolean pass = problems.isEmpty();
        return new ScoreResult(value, pass ? ScoreResult.PASS : ScoreResult.FAIL,
                pass ? "tool calls match (" + mode + ")" : Json.abbreviate(String.join("; ", problems)),
                Map.of("executed", names(executed), "mode", mode));
    }

    private static int strict(List<JsonNode> want, List<ToolCall> got, List<String> problems) {
        int matched = 0;
        for (int i = 0; i < Math.max(want.size(), got.size()); i++) {
            if (i >= want.size()) {
                problems.add("unexpected extra call '" + got.get(i).name() + "' at step " + (i + 1));
            } else if (i >= got.size()) {
                problems.add("missing call '" + want.get(i).path("name").asString() + "' at step " + (i + 1));
            } else {
                String why = mismatch(want.get(i), got.get(i));
                if (why == null) matched++; else problems.add("step " + (i + 1) + ": " + why);
            }
        }
        return matched;
    }

    private static int ordered(List<JsonNode> want, List<ToolCall> got, List<String> problems) {
        int j = 0;
        int matched = 0;
        for (JsonNode w : want) {
            boolean found = false;
            while (j < got.size()) {
                if (mismatch(w, got.get(j++)) == null) {
                    found = true;
                    break;
                }
            }
            if (found) matched++; else problems.add("expected call " + describe(w) + " not found in order");
        }
        return matched;
    }

    private static int unordered(List<JsonNode> want, List<ToolCall> got, List<String> problems, boolean exact) {
        List<ToolCall> pool = new ArrayList<>(got);
        int matched = 0;
        for (JsonNode w : want) {
            ToolCall hit = null;
            for (ToolCall call : pool) {
                if (mismatch(w, call) == null) {
                    hit = call;
                    break;
                }
            }
            if (hit != null) {
                pool.remove(hit);
                matched++;
            } else {
                problems.add("expected call " + describe(w) + " not found" + closest(w, got));
            }
        }
        if (exact && !pool.isEmpty()) {
            problems.add("unexpected calls " + names(pool));
        }
        return matched;
    }

    private static String mismatch(JsonNode want, ToolCall got) {
        String name = want.path("name").asString();
        if (!name.equals(got.name())) {
            return "expected '" + name + "', got '" + got.name() + "'";
        }
        if (want.has("args")) {
            List<String> d = Json.subsetDiff(want.get("args"), got.arguments() == null ? Json.object() : got.arguments());
            if (!d.isEmpty()) {
                return "'" + name + "' args " + d.get(0);
            }
        }
        return null;
    }

    private static String closest(JsonNode want, List<ToolCall> got) {
        for (ToolCall call : got) {
            if (call.name().equals(want.path("name").asString())) {
                return " (closest: " + mismatch(want, call) + ")";
            }
        }
        return "";
    }

    private static String describe(JsonNode w) {
        return "'" + w.path("name").asString() + "'" + (w.has("args") ? " " + Json.abbreviate(Json.write(w.get("args"))) : "");
    }

    private static List<String> names(List<ToolCall> calls) {
        return calls.stream().map(ToolCall::name).toList();
    }
}
