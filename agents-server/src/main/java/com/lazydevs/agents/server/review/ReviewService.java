package com.lazydevs.agents.server.review;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.lazydevs.agents.eval.calibration.Agreement;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.config.ScorerSpec;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.JudgeGateway;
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

    public static final String OPEN = "open";
    public static final String LABELED = "labeled";

    public record Item(String id, String experimentId, String caseId, int trial, String scorer, String judgeKey,
                       boolean judgePass, Double judgeValue, String reason, String status, String reasoning) {}

    public record Calibration(String judgeKey, int n, double accuracy, double kappa, boolean canGate, String kind,
                              java.sql.Timestamp createdAt) {}

    private final JdbcClient jdbc;
    private final ResultStore results;
    private final PlatformAudit audit;
    private final double threshold;
    private final int minItems;
    private final boolean require;

    public ReviewService(JdbcClient jdbc, ResultStore results, PlatformAudit audit,
                         @Value("${agents.calibration.kappa-threshold:0.7}") double threshold,
                         @Value("${agents.calibration.min-items:30}") int minItems,
                         @Value("${agents.calibration.required:true}") boolean require) {
        this.jdbc = jdbc;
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
                int n = jdbc.sql("""
                        insert into review_items (id, tenant_id, experiment_id, case_id, trial, scorer, judge_key, judge_pass, judge_value, reason)
                        select ?, ?, ?, ?, ?, ?, ?, ?, ?, ? where not exists (select 1 from review_items
                          where tenant_id = ? and experiment_id = ? and case_id = ? and trial = ? and scorer = ?)""")
                        .params(newId("rv_"), tenant, experimentId, c.caseId(), c.trial(), e.getKey(), e.getValue(), s.passed(), s.value(), reason,
                                tenant, experimentId, c.caseId(), c.trial(), e.getKey())
                        .update();
                added += n;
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
        return jdbc.sql("""
                select id, experiment_id, case_id, trial, scorer, judge_key, judge_pass, judge_value, reason, status
                from review_items where tenant_id = ? and (cast(? as varchar) is null or status = ?) order by created_at, id limit ?""")
                .params(tenant, status, status, limit)
                .query((rs, i) -> new Item(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5),
                        rs.getString(6), rs.getBoolean(7), rs.getObject(8) == null ? null : rs.getDouble(8), rs.getString(9),
                        rs.getString(10), null))
                .list();
    }

    /** One item with what a reviewer needs: the judge's reasoning and the trace. */
    public record Label(String actor, boolean humanPass, String comment, java.sql.Timestamp createdAt) {}

    /** What a reviewer needs to judge the judge: its verdict, what the agent was asked (null when no span recorded it), what the agent did, and earlier labels. */
    public record Detail(Item item, ScoreResult judge, tools.jackson.databind.JsonNode input, tools.jackson.databind.JsonNode output, List<com.lazydevs.agents.eval.model.ToolCall> toolCalls,
                         tools.jackson.databind.JsonNode endState, List<Label> labels) {}

    public Optional<Detail> detail(String tenant, String id) {
        return queue(tenant, null, 100_000).stream().filter(i -> i.id().equals(id)).findFirst().map(i -> {
            CaseResult c = results.find(tenant, i.experimentId()).flatMap(r -> r.results().stream()
                    .filter(x -> x.caseId().equals(i.caseId()) && x.trial() == i.trial()).findFirst()).orElse(null);
            var labels = jdbc.sql("select actor, human_pass, comment, created_at from labels where tenant_id = ? and item_id = ? order by created_at")
                    .params(tenant, id).query(Label.class).list();
            return c == null ? new Detail(i, null, null, null, List.of(), null, labels)
                    : new Detail(i, c.scores().get(i.scorer()), asked(c), c.trace().output(), c.trace().toolCalls(), c.trace().endState(), labels);
        });
    }

    private static tools.jackson.databind.JsonNode asked(CaseResult c) {
        return c.trace().spans().stream().map(com.lazydevs.agents.eval.model.Span::input).filter(n -> n != null && !n.isNull()).findFirst().orElse(null);
    }

    /** Records a reviewer's verdict. One label per reviewer per item; labeling again replaces it. */
    @Transactional
    public void label(String tenant, String actor, String itemId, boolean humanPass, String comment) {
        int exists = jdbc.sql("select count(*) from review_items where tenant_id = ? and id = ?").params(tenant, itemId).query(Integer.class).single();
        if (exists == 0) {
            throw new IllegalArgumentException("no review item " + itemId);
        }
        String c = comment == null ? null : comment.length() > 4000 ? comment.substring(0, 4000) : comment;
        jdbc.sql("delete from labels where tenant_id = ? and item_id = ? and actor = ?").params(tenant, itemId, actor).update();
        jdbc.sql("insert into labels (id, tenant_id, item_id, actor, human_pass, comment) values (?, ?, ?, ?, ?, ?)")
                .params(newId("lb_"), tenant, itemId, actor, humanPass, c).update();
        jdbc.sql("update review_items set status = ? where tenant_id = ? and id = ?").params(LABELED, tenant, itemId).update();
        audit.record(tenant, actor, "label.put", itemId, Json.object().put("pass", humanPass));
    }

    // ---- calibration --------------------------------------------------------------------------------

    record Labeled(Item item, boolean humanPass) {}

    /** Labeled items for a judge; with several reviewers, the majority label (ties count as fail). */
    List<Labeled> labeled(String tenant, String judgeKey) {
        Map<String, int[]> votes = new HashMap<>();
        jdbc.sql("select l.item_id, l.human_pass from labels l join review_items r on r.id = l.item_id and r.tenant_id = l.tenant_id where l.tenant_id = ? and r.judge_key = ?")
                .params(tenant, judgeKey).query((rs, i) -> {
                    int[] v = votes.computeIfAbsent(rs.getString(1), x -> new int[2]);
                    v[rs.getBoolean(2) ? 0 : 1]++;
                    return null;
                }).list();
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
     */
    public Calibration recheck(String tenant, String actor, EvalService.Prepared p, String scorerName, JudgeGateway uncached) {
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
        Map<String, ExperimentResult> exps = new HashMap<>();
        for (Labeled l : labeled(tenant, key)) {
            ExperimentResult r = exps.computeIfAbsent(l.item().experimentId(), id -> results.find(tenant, id).orElse(null));
            EvalCase c = cases.get(l.item().caseId());
            if (r == null || c == null) {
                continue;
            }
            var cr = r.results().stream().filter(x -> x.caseId().equals(c.id()) && x.trial() == l.item().trial()).findFirst();
            if (cr.isEmpty()) {
                continue;
            }
            ScoreResult now = scorer.score(c, cr.get().trace(), c.expectation(scorerName, spec.type()), spec.config(), ctx);
            if (ScoreResult.ERROR.equals(now.label())) {
                continue;
            }
            if (now.passed() != l.item().judgePass()) {
                flips++;
            }
            pairs.add(new Agreement.Pair(now.passed(), l.humanPass()));
        }
        var detail = Json.object().put("verdictFlips", flips);
        latest(tenant, key).ifPresent(prev -> detail.put("previousKappa", prev.kappa()));
        return store(tenant, actor, key, Agreement.of(pairs), "recheck", detail);
    }

    private Calibration store(String tenant, String actor, String key, Agreement a, String kind, tools.jackson.databind.node.ObjectNode detail) {
        boolean ok = a.canGate(threshold, minItems);
        var d = detail == null ? Json.object() : detail;
        d.put("bothPass", a.bothPass()).put("bothFail", a.bothFail()).put("judgePassHumanFail", a.judgePassHumanFail())
                .put("judgeFailHumanPass", a.judgeFailHumanPass()).put("threshold", threshold).put("minItems", minItems);
        jdbc.sql("insert into calibrations (id, tenant_id, judge_key, n, accuracy, kappa, can_gate, kind, detail_json) values (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(newId("cal_"), tenant, key, a.n(), a.accuracy(), a.kappa(), ok, kind, Json.write(d)).update();
        audit.record(tenant, actor, "calibration." + kind, key, Json.object().put("n", a.n()).put("kappa", a.kappa()).put("canGate", ok));
        return new Calibration(key, a.n(), a.accuracy(), a.kappa(), ok, kind, null);
    }

    public Optional<Calibration> latest(String tenant, String judgeKey) {
        return jdbc.sql("select judge_key, n, accuracy, kappa, can_gate, kind, created_at from calibrations where tenant_id = ? and judge_key = ? order by created_at desc, id desc limit 1")
                .params(tenant, judgeKey).query(Calibration.class).optional();
    }

    public List<Calibration> calibrations(String tenant) {
        return jdbc.sql("select judge_key, n, accuracy, kappa, can_gate, kind, created_at from calibrations where tenant_id = ? order by created_at desc limit 200")
                .param(tenant).query(Calibration.class).list();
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
