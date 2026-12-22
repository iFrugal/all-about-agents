package com.lazydevs.agents.eval.scoring.builtin;

import java.util.regex.Pattern;

import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.scoring.Scorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import tools.jackson.databind.JsonNode;

/**
 * Regular expression match (config.mode: "find" default, or "full"). Matching runs on a deadline so a
 * catastrophic pattern cannot hang the run (ReDoS).
 */
public final class RegexScorer implements Scorer {
    private static final long DEADLINE_MS = 1_000;

    @Override public String type() { return "regex"; }
    @Override public String version() { return "regex/1"; }

    @Override
    public ScoreResult score(EvalCase c, Trace t, JsonNode expected, JsonNode config, ScorerContext ctx) {
        Pattern p = Pattern.compile(expected.asString(), Outputs.cfgBool(config, "caseSensitive", true) ? 0 : Pattern.CASE_INSENSITIVE);
        String text = Outputs.text(t, config);
        boolean full = "full".equals(Outputs.cfgText(config, "mode", "find"));
        try {
            var m = p.matcher(new DeadlineCharSequence(text, System.currentTimeMillis() + DEADLINE_MS));
            boolean ok = full ? m.matches() : m.find();
            return ScoreResult.of(ok, (ok ? "matches /" : "does not match /") + expected.asString() + "/");
        } catch (DeadlineCharSequence.Timeout e) {
            return ScoreResult.error("regex took longer than " + DEADLINE_MS + " ms; simplify the pattern");
        }
    }

    static final class DeadlineCharSequence implements CharSequence {
        static final class Timeout extends RuntimeException {
            private static final long serialVersionUID = 1L;
        }

        private final CharSequence inner;
        private final long deadline;

        DeadlineCharSequence(CharSequence inner, long deadline) {
            this.inner = inner;
            this.deadline = deadline;
        }

        @Override
        public char charAt(int index) {
            if ((index & 0x3FF) == 0 && System.currentTimeMillis() > deadline) {
                throw new Timeout();
            }
            return inner.charAt(index);
        }

        @Override public int length() { return inner.length(); }
        @Override public CharSequence subSequence(int s, int e) { return new DeadlineCharSequence(inner.subSequence(s, e), deadline); }
        @Override public String toString() { return inner.toString(); }
    }
}
