package com.lazydevs.agents.eval.pairwise;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeRequest;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.security.UntrustedContent;

/**
 * Pairwise judge: which of two runs answered each case better. Each pair is judged twice with the order
 * swapped, and only a consistent preference counts as a win, which cancels the judge's position bias.
 */
public final class PairwiseJudge {

    public static final String PROMPT_VERSION = "pairwise-prompt/1";
    private static final Pattern JSON = Pattern.compile("\\{[\\s\\S]*}");

    public record CaseVerdict(String caseId, String winner, String reasoning) {}

    public record Result(String a, String b, int aWins, int bWins, int ties, List<CaseVerdict> cases) {
        public double aWinRate() {
            int n = aWins + bWins + ties;
            return n == 0 ? 0 : (aWins + 0.5 * ties) / n;
        }
    }

    private final JudgeGateway gateway;
    private final JudgeSpec judge;

    public PairwiseJudge(JudgeGateway gateway, JudgeSpec judge) {
        this.gateway = gateway;
        this.judge = judge;
    }

    public Result compare(ExperimentResult a, ExperimentResult b, String rubric) {
        Map<String, CaseResult> bFirst = new java.util.LinkedHashMap<>();
        b.results().forEach(r -> bFirst.putIfAbsent(r.caseId(), r));
        List<CaseVerdict> verdicts = new ArrayList<>();
        int aw = 0, bw = 0, ties = 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (CaseResult ra : a.results()) {
            if (!seen.add(ra.caseId()) || !bFirst.containsKey(ra.caseId())) {
                continue;
            }
            CaseResult rb = bFirst.get(ra.caseId());
            String outA = Json.asText(ra.trace().output());
            String outB = Json.asText(rb.trace().output());
            String first = ask(rubric, ra, outA, outB);
            String second = ask(rubric, ra, outB, outA);
            String winner;
            if ("1".equals(first) && "2".equals(second)) {
                winner = "a";
                aw++;
            } else if ("2".equals(first) && "1".equals(second)) {
                winner = "b";
                bw++;
            } else {
                winner = "tie";
                ties++;
            }
            verdicts.add(new CaseVerdict(ra.caseId(), winner, "order 1: " + first + ", order 2: " + second));
        }
        return new Result(a.id(), b.id(), aw, bw, ties, verdicts);
    }

    private String ask(String rubric, CaseResult c, String first, String second) {
        UntrustedContent spot = new UntrustedContent("pair");
        String prompt = "## Rubric\n" + rubric + "\n\n## Response 1\n" + spot.wrap("response-1", first).text()
                + "\n\n## Response 2\n" + spot.wrap("response-2", second).text()
                + "\n\nWhich response better satisfies the rubric? Reply with only JSON: {\"reasoning\": \"...\", \"winner\": \"1\" | \"2\" | \"tie\"}";
        var hints = Json.object();
        hints.put("first", first);
        hints.put("second", second);
        var resp = gateway.complete(new JudgeRequest(judge, "You compare two responses fairly. " + spot.systemPreamble(),
                prompt, PROMPT_VERSION, hints));
        Matcher m = JSON.matcher(resp.text() == null ? "" : resp.text());
        if (!m.find()) {
            return "tie";
        }
        try {
            String w = Json.parse(m.group()).path("winner").asString("tie");
            return w.equals("1") || w.equals("2") ? w : "tie";
        } catch (RuntimeException e) {
            return "tie";
        }
    }
}
