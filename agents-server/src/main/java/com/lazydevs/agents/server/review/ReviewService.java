package com.lazydevs.agents.server.review;

import com.lazydevs.agents.api.store.ReviewStore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lazydevs.agents.server.canary.CheckRunner;
import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.lazydevs.agents.eval.calibration.Agreement;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.config.ScorerSpec;
import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import com.lazydevs.agents.eval.scoring.builtin.LlmJudgeScorer;

/**
 * Human review and judge calibration. Judge verdicts that failed, sit near the threshold, or fall in a random
 * sample go to a review queue; reviewers label them pass or fail with a comment. Labels give each judge (scorer
 * name, rubric, judge model and prompt version) an agreement score, Cohen's kappa. A judge below the threshold,
 * or never measured, runs as advisory: it is reported but does not gate or count. A recheck scores the labeled
 * items again with no cache, so a judge model that changed behind the same name shows up as lower agreement.
 */
@Service
public class ReviewService {

    public static final String OPEN = ReviewStore.Status.OPEN.value();
    public static final String LABELED = ReviewStore.Status.LABELED.value();

    public record Item(String id, String experimentId, String caseId, int trial, String scorer, String judgeKey,
                       boolean judgePass, Double judgeValue, String reason, String status, String reasoning) {}

    public record Calibration(String judgeKey, int n, double accuracy, double kappa, boolean canGate, String kind,
                              java.sql.Timestamp createdAt) {}

    /** The largest share of labeled items the judge may fail to grade, as for the errored cases of a drift check. */
    private static final double MAX_ERROR_SHARE = DriftDetector.Settings.DEFAULT.maxErrorShare();

    /** The judge failed to grade too many items to say how well it agrees with people. The message is safe to show. */
    public static final class NotMeasured extends CheckRunner.CheckFailed {
        NotMeasured(int errors, int items, String why) {
            super(CheckRunner.reason(new RuntimeException("the judge could not grade %d of %d labeled items, so its agreement was not measured: %s"
                    .formatted(errors, items, why))), null);
        }
    }

    private final ReviewStore store;
    private final ResultStore results;
    private final PlatformAudit audit;
    private final double threshold;
    private final int minItems;
    private final boolean require;

    public ReviewService(ReviewStore store, ResultStore results, PlatformAudit audit,
                         @Value("${agents.calibration.kappa-threshold:0.7}") double threshold,
                         @Value("${agents.calibration.min-items:30}") int minItems,
                         @Value("${agents.calibration.required:true}") boolean require) {
        this.store = store;
        this.results = results;
        this.audit = audit;
        this.threshold = threshold;
        this.minItems = minItems;
        this.require = require;
    }

    /** Identifies a judge: the scorer, a hash of its config (rubric), the judge model and the prompt version. */
    public static String judgeKey(ScorerSpec spec, JudgeSpec experimentJudge) {
        JudgeSpec j = experimentJudge;
        if (spec.config() != null && spec.config().has("judge")) {
            j = Json.MAPPER.treeToValue(spec.config().get("judge"), JudgeSpec.class);
        }
        String cfg = spec.config() == null ? "{}" : Json.canonical(spec.config());
        return spec.effectiveName() + "@" + Json.sha256(cfg).substring(0, 12) + "|" + j.id() + "|" + LlmJudgeScorer.PROMPT_VERSION;
    }

    static boolean offline(ScorerSpec spec, JudgeSpec experimentJudge) {
        JudgeSpec j = spec.config() != null && spec.config().has("judge")
                ? Json.MAPPER.treeToValue(spec.config().get("judge"), JudgeSpec.class) : experimentJudge;
        return "offline".equals(j.provider());
    }

    // ---- queue --------------------------------------------------------------------------------------

    /**
     * Queues judge verdicts from an experiment: every failure, every score within {@code band} of 0.5, and a
     * deterministic sample of the rest (so a rerun queues the same items). Returns how many were added.
     */
    @Transactional
    public int enqueue(String tenant, String actor, String experimentId, List<ScorerSpec> specs, JudgeSpec judge,
                       double sampleRate, double band) {
        ExperimentResult r = results.find(tenant, experimentId).orElseThrow(() -> new IllegalArgumentException("no experiment " + experimentId));
        Map<String, String> keys = new HashMap<>();
        specs.stream().filter(s -> "llm_judge".equals(s.type())).forEach(s -> keys.put(s.effectiveName(), judgeKey(s, judge)));
        int added = 0;
        for (CaseResult c : r.results()) {
            for (var e : keys.entrySet()) {
                ScoreResult s = c.scores().get(e.getKey());
                if (s == null || ScoreResult.SKIPPED.equals(s.label()) || ScoreResult.ERROR.equals(s.label())) {
                    continue;
                }
                String reason = !s.passed() ? "failed" : Math.abs(s.value() - 0.5) <= band ? "borderline"
                        : sampled(experimentId + c.caseId() + c.trial() + e.getKey(), sampleRate) ? "sample" : null;
                if (reason == null) {
                    continue;
                }
                if (store.enqueue(tenant, new ReviewStore.Item(newId("rv_"), experimentId, c.caseId(), c.trial(), e.getKey(), e.getValue(),
                        s.passed(), s.value(), reason, ReviewStore.Status.OPEN))) {
                    added++;
                }
            }
        }
        audit.record(tenant, actor, "review.enqueue", experimentId, Json.object().put("added", added));
        return added;
    }

    static boolean sampled(String key, double rate) {
        if (rate <= 0) return false;
        if (rate >= 1) return true;
        long h = Long.parseUnsignedLong(Json.sha256(key).substring(0, 15), 16);
        return (h % 10_000) < rate * 10_000;
    }

    public List<Item> queue(String tenant, String status, int limit) {
        ReviewStore.Status st = status == null ? null : ReviewStore.Status.of(status);
        return store.list(tenant, st, limit).stream().map(ReviewService::of).toList();
    }

    private static Item of(ReviewStore.Item i) {
        return new Item(i.id(), i.experimentId(), i.caseId(), i.trial(), i.scorer(), i.judgeKey(), i.judgePass(), i.judgeValue(), i.reason(),
                i.status().value(), null);
    }

    /** One item with what a reviewer needs: the judge's reasoning and the trace. */
    public record Label(String actor, boolean humanPass, String comment, java.sql.Timestamp createdAt) {}

    /** What a reviewer needs to judge the judge: its verdict, what the agent was asked (null when no span recorded it), what the agent did, and earlier labels. */
    public record Detail(Item item, ScoreResult judge, tools.jackson.databind.JsonNode input, tools.jackson.databind.JsonNode output, List<com.lazydevs.agents.eval.model.ToolCall> toolCalls,
                         tools.jackson.databind.JsonNode endState, List<Label> labels) {}

    public Optional<Detail> detail(String tenant, String id) {
        return store.find(tenant, id).map(ReviewService::of).map(i -> {
            CaseResult c = results.find(tenant, i.experimentId()).flatMap(r -> r.results().stream()
                    .filter(x -> x.caseId().equals(i.caseId()) && x.trial() == i.trial()).findFirst()).orElse(null);
            var labels = store.labels(tenant, id).stream().map(l -> new Label(l.actor(), l.humanPass(), l.comment(), l.createdAt())).toList();
            return c == null ? new Detail(i, null, null, null, List.of(), null, labels)
                    : new Detail(i, c.scores().get(i.scorer()), asked(c), c.trace().output(), c.trace().toolCalls(), c.trace().endState(), labels);
        });
    }

    private static tools.jackson.databind.JsonNode asked(CaseResult c) {
        return c.trace().spans().stream().map(com.lazydevs.agents.eval.model.Span::input).filter(n -> n != null && !n.isNull()).findFirst().orElse(null);
    }

    /** Records a reviewer's verdict. One label per reviewer per item; labeling again replaces it. */
    public void label(String tenant, String actor, String itemId, boolean humanPass, String comment) {
        String c = comment == null ? null : comment.length() > 4000 ? comment.substring(0, 4000) : comment;
        if (!store.label(tenant, itemId, newId("lb_"), actor, humanPass, c)) {
            throw new IllegalArgumentException("no review item " + itemId);
        }
        audit.record(tenant, actor, "label.put", itemId, Json.object().put("pass", humanPass));
    }

    // ---- calibration --------------------------------------------------------------------------------

    record Labeled(Item item, boolean humanPass) {}

    /** Labeled items for a judge; with several reviewers, the majority label (ties count as fail). */
    List<Labeled> labeled(String tenant, String judgeKey) {
        Map<String, int[]> votes = new HashMap<>();
        for (var l : store.labelsForJudge(tenant, judgeKey)) {
            votes.computeIfAbsent(l.getKey(), x -> new int[2])[l.getValue() ? 0 : 1]++;
        }
        List<Labeled> out = new ArrayList<>();
        for (Item i : queue(tenant, LABELED, 100_000)) {
            int[] v = votes.get(i.id());
            if (i.judgeKey().equals(judgeKey) && v != null) {
                out.add(new Labeled(i, v[0] > v[1]));
            }
        }
        return out;
    }

    public Calibration calibrate(String tenant, String actor, String judgeKey) {
        var pairs = labeled(tenant, judgeKey).stream().map(l -> new Agreement.Pair(l.item().judgePass(), l.humanPass())).toList();
        return store(tenant, actor, judgeKey, Agreement.of(pairs), "labels", null);
    }

    /**
     * Scores every labeled item again with the judge as it answers today, bypassing the cache, and measures
     * agreement with the human labels. A drop against the last calibration means the judge changed.
     *
     * <p>A call that failed or was rate limited, or a reply that holds no verdict, is an error and not a disagreement: it
     * is left out and counted. With too many of them nothing is measured or stored.
     *
     * @throws NotMeasured when too many calls failed to tell
     */
    public Calibration recheck(String tenant, String actor, EvalService.Prepared p, String scorerName, JudgeGateway uncached) {
        return recheck(tenant, actor, p, scorerName, uncached, () -> { });
    }

    /** @param goOn asked before each judge call and before the measurement is stored; it throws to give up */
    Calibration recheck(String tenant, String actor, EvalService.Prepared p, String scorerName, JudgeGateway uncached, Runnable goOn) {
        var cfg = p.loaded().config();
        ScorerSpec spec = cfg.scorers().stream().filter(s -> s.effectiveName().equals(scorerName)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no scorer named " + scorerName + " in the config"));
        String key = judgeKey(spec, cfg.judgeOrDefault());
        Map<String, EvalCase> cases = new HashMap<>();
        p.dataset().cases().forEach(c -> cases.put(c.id(), c));
        var scorer = new LlmJudgeScorer();
        var ctx = new ScorerContext(uncached, cfg.judgeOrDefault());
        List<Agreement.Pair> pairs = new ArrayList<>();
        int flips = 0;
        int errors = 0;
        String lastFailure = null;
        Map<String, ExperimentResult> exps = new HashMap<>();
        List<Labeled> labeled = labeled(tenant, key);
        for (Labeled l : labeled) {
            ExperimentResult r = exps.computeIfAbsent(l.item().experimentId(), id -> results.find(tenant, id).orElse(null));
            EvalCase c = cases.get(l.item().caseId());
            if (r == null || c == null) {
                continue;
            }
            var cr = r.results().stream().filter(x -> x.caseId().equals(c.id()) && x.trial() == l.item().trial()).findFirst();
            if (cr.isEmpty()) {
                continue;
            }
            goOn.run();
            String failed;
            ScoreResult now = null;
            try {
                now = ScopedValue.where(LlmCallContext.TENANT, tenant)
                        .call(() -> scorer.score(c, cr.get().trace(), c.expectation(scorerName, spec.type()), spec.config(), ctx));
                failed = now.errored() ? now.reason() : null;
            } catch (RuntimeException e) {
                failed = CheckRunner.reason(e);
            }
            if (failed != null) {
                // Stops as soon as the rest could not change that: each further call may wait for a rate limit in vain.
                if (++errors > MAX_ERROR_SHARE * labeled.size()) throw new NotMeasured(errors, labeled.size(), failed);
                lastFailure = failed;
                continue;
            }
            if (now.passed() != l.item().judgePass()) {
                flips++;
            }
            pairs.add(new Agreement.Pair(now.passed(), l.humanPass()));
        }
        goOn.run();
        Agreement a = Agreement.of(pairs);
        if (a.n() == 0 && errors == 0) {
            // Nothing to measure, for example because the labeled cases left the dataset. What is known about the judge stands.
            return new Calibration(key, 0, a.accuracy(), a.kappa(), false, "recheck", null);
        }
        // A judge needs a number of verdicts to gate. It must not lose that right because some calls failed.
        if (a.n() == 0 || (a.n() < minItems && a.n() + errors >= minItems)) throw new NotMeasured(errors, labeled.size(), lastFailure);
        var detail = Json.object().put("verdictFlips", flips).put("errors", errors);
        latest(tenant, key).ifPresent(prev -> detail.put("previousKappa", prev.kappa()));
        return store(tenant, actor, key, a, "recheck", detail);
    }

    private Calibration store(String tenant, String actor, String key, Agreement a, String kind, tools.jackson.databind.node.ObjectNode detail) {
        boolean ok = a.canGate(threshold, minItems);
        var d = detail == null ? Json.object() : detail;
        d.put("bothPass", a.bothPass()).put("bothFail", a.bothFail()).put("judgePassHumanFail", a.judgePassHumanFail())
                .put("judgeFailHumanPass", a.judgeFailHumanPass()).put("threshold", threshold).put("minItems", minItems);
        store.saveCalibration(tenant, newId("cal_"), new ReviewStore.Calibration(key, a.n(), a.accuracy(), a.kappa(), ok, kind, Json.write(d), null));
        audit.record(tenant, actor, "calibration." + kind, key, Json.object().put("n", a.n()).put("kappa", a.kappa()).put("canGate", ok));
        return new Calibration(key, a.n(), a.accuracy(), a.kappa(), ok, kind, null);
    }

    public Optional<Calibration> latest(String tenant, String judgeKey) {
        return store.latestCalibration(tenant, judgeKey).map(ReviewService::of);
    }

    public List<Calibration> calibrations(String tenant) {
        return store.calibrations(tenant, 200).stream().map(ReviewService::of).toList();
    }

    private static Calibration of(ReviewStore.Calibration c) {
        return new Calibration(c.judgeKey(), c.n(), c.accuracy(), c.kappa(), c.canGate(), c.kind(), c.createdAt());
    }

    /**
     * Judges that may not gate this run: any LLM judge whose latest calibration is below the bar or missing.
     * The offline heuristic judge is deterministic and exempt. Off when agents.calibration.required is false.
     */
    public Set<String> advisoryJudges(String tenant, List<ScorerSpec> specs, JudgeSpec judge) {
        if (!require) {
            return Set.of();
        }
        Set<String> out = new java.util.TreeSet<>();
        for (ScorerSpec s : specs) {
            if ("llm_judge".equals(s.type()) && !offline(s, judge)
                    && !latest(tenant, judgeKey(s, judge)).map(Calibration::canGate).orElse(false)) {
                out.add(s.effectiveName());
            }
        }
        return out;
    }

    private static String newId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }
}
