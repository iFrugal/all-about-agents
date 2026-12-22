package com.lazydevs.agents.eval.scoring.builtin;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.scoring.Scorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import tools.jackson.databind.JsonNode;

/** Numeric match with config.absTolerance and/or config.relTolerance. Takes the first number in text output. */
public final class NumericScorer implements Scorer {
    private static final Pattern NUMBER = Pattern.compile("-?\\d[\\d,]*(\\.\\d+)?([eE][-+]?\\d+)?");

    @Override public String type() { return "numeric"; }
    @Override public String version() { return "numeric/1"; }

    @Override
    public ScoreResult score(EvalCase c, Trace t, JsonNode expected, JsonNode config, ScorerContext ctx) {
        double want = expected.isNumber() ? expected.doubleValue() : Double.parseDouble(expected.asString());
        JsonNode v = Outputs.json(t, config);
        Double got = null;
        if (v.isNumber()) {
            got = v.doubleValue();
        } else {
            Matcher m = NUMBER.matcher(v.asString(""));
            if (m.find()) {
                got = Double.parseDouble(m.group().replace(",", ""));
            }
        }
        if (got == null) {
            return ScoreResult.fail("no number in the output");
        }
        double abs = Outputs.cfgNum(config, "absTolerance", 0);
        double rel = Outputs.cfgNum(config, "relTolerance", 0);
        double diff = Math.abs(got - want);
        boolean ok = diff <= Math.max(abs, rel * Math.abs(want)) + 1e-12;
        return ScoreResult.of(ok, "expected " + want + ", got " + got + (ok ? " (within tolerance)" : ""));
    }
}
