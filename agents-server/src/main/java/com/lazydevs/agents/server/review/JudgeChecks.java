package com.lazydevs.agents.server.review;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.JobLockStore;
import com.lazydevs.agents.api.store.JudgeCheckStore;
import com.lazydevs.agents.api.store.JudgeCheckStore.Check;
import com.lazydevs.agents.eval.config.ScorerSpec;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.server.canary.AlertSink;
import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.service.Workspace;
import com.lazydevs.agents.server.tenancy.PlatformAudit;

/**
 * Scheduled judge drift checks. On each cron time an LLM judge scores the items people labeled again, with no cache
 * ({@link ReviewService#recheck}), and agreement is compared with the calibration before it. A fall in kappa larger
 * than the check's {@code maxDrop}, or a judge that could gate and no longer can, raises a JUDGE alert: the judge
 * model behind the same name has changed how it grades.
 *
 * <p>Every server ticks; a check runs on the one that takes its lock. A check runs first at its next cron time after
 * it is saved, and a failed run waits for the next cron time like a good one.
 */
@Service
public class JudgeChecks {

    private static final Logger log = LoggerFactory.getLogger(JudgeChecks.class);
    static final double DEFAULT_MAX_DROP = 0.1;

    public record Outcome(ReviewService.Calibration calibration, Double previousKappa, boolean alert, String headline, String alertId) {}

    private final JudgeCheckStore store;
    private final ReviewService reviews;
    private final EvalService eval;
    private final Workspace workspace;
    private final AlertSink alerts;
    private final PlatformAudit audit;
    private final JobLockStore locks;
    private final Duration lockAtMost;
    private final String owner = "judge-checks@" + ProcessHandle.current().pid() + "-" + java.util.UUID.randomUUID().toString().substring(0, 8);

    public JudgeChecks(JudgeCheckStore store, ReviewService reviews, EvalService eval, Workspace workspace, AlertSink alerts, PlatformAudit audit,
                       JobLockStore locks, @Value("${agents.judge-checks.lock-at-most:PT2H}") Duration lockAtMost) {
        this.store = store;
        this.reviews = reviews;
        this.eval = eval;
        this.workspace = workspace;
        this.alerts = alerts;
        this.audit = audit;
        this.locks = locks;
        this.lockAtMost = lockAtMost;
    }

    public Check put(String tenant, String actor, String name, String configPath, String scorer, String cron, String webhookUrl, Double maxDrop,
                     boolean enabled) throws java.io.IOException {
        if (name == null || !name.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")) throw new IllegalArgumentException("name: letters, digits, '.', '_' and '-'");
        if (cron == null) throw new IllegalArgumentException("cron is required");
        CronExpression.parse(cron);
        double drop = maxDrop == null ? DEFAULT_MAX_DROP : maxDrop;
        if (drop < 0 || drop > 2) throw new IllegalArgumentException("maxDrop must be between 0 and 2");
        ScorerSpec spec = judgeScorer(configPath, scorer);
        if (webhookUrl != null && !webhookUrl.isBlank() && !webhookUrl.startsWith("https://")) {
            throw new IllegalArgumentException("webhookUrl must be https");
        }
        store.put(new Check(tenant, name, configPath, spec.effectiveName(), cron, webhookUrl == null || webhookUrl.isBlank() ? null : webhookUrl, drop,
                enabled, null, null, null, null));
        audit.record(tenant, actor, "judge-check.put", name, Json.object().put("config", configPath).put("scorer", scorer).put("cron", cron));
        return store.find(tenant, name).orElseThrow();
    }

    public List<Check> list(String tenant) {
        return store.list(tenant);
    }

    public Optional<Check> find(String tenant, String name) {
        return store.find(tenant, name);
    }

    public boolean delete(String tenant, String actor, String name) {
        boolean gone = store.delete(tenant, name);
        if (gone) audit.record(tenant, actor, "judge-check.delete", name, Json.object());
        return gone;
    }

    /** Runs a check now and records the result; failures are recorded on the check and rethrown. */
    public Outcome runOnce(String tenant, String actor, Check c) throws java.io.IOException {
        Timestamp at = new Timestamp(System.currentTimeMillis());
        try {
            var prepared = eval.prepare(workspace.resolve(c.configPath()));
            var cfg = prepared.loaded().config();
            ScorerSpec spec = judgeScorer(c.configPath(), c.scorer());
            String key = ReviewService.judgeKey(spec, cfg.judgeOrDefault());
            Optional<ReviewService.Calibration> before = reviews.latest(tenant, key);
            var now = reviews.recheck(tenant, actor, prepared, c.scorer(), eval.uncachedJudge());
            if (now.n() == 0) {
                store.ran(tenant, c.name(), at, null, "no labeled items for this judge yet: label some in Reviews first");
                return new Outcome(now, before.map(ReviewService.Calibration::kappa).orElse(null), false, null, null);
            }
            store.ran(tenant, c.name(), at, now.kappa(), null);
            if (before.isEmpty() || before.get().n() == 0) {
                return new Outcome(now, null, false, null, null);
            }
            var prev = before.get();
            double fall = prev.kappa() - now.kappa();
            boolean lostGate = prev.canGate() && !now.canGate();
            if (fall <= c.maxDrop() && !lostGate) {
                return new Outcome(now, prev.kappa(), false, null, null);
            }
            String headline = "Judge %s agrees less with reviewers: kappa %.2f, was %.2f, on %d labeled items%s".formatted(
                    c.scorer(), now.kappa(), prev.kappa(), now.n(), lostGate ? ". It no longer gates releases" : "");
            var detail = Json.object().put("judgeKey", key).put("kappa", now.kappa()).put("previousKappa", prev.kappa())
                    .put("n", now.n()).put("accuracy", now.accuracy()).put("canGate", now.canGate()).put("maxDrop", c.maxDrop());
            String id = alerts.recordJudge(tenant, c.name(), headline, detail, c.webhookUrl());
            return new Outcome(now, prev.kappa(), true, headline, id);
        } catch (RuntimeException | java.io.IOException e) {
            store.ran(tenant, c.name(), at, null, SecretRedactor.global().redact(String.valueOf(e.getMessage())));
            throw e;
        }
    }

    /** Runs each enabled check whose next cron time, after its last run or its creation, has passed. */
    @Scheduled(fixedDelayString = "${agents.judge-checks.tick-ms:60000}", initialDelay = 15000)
    public void tick() {
        for (Check c : store.enabled()) {
            try {
                if (due(c, Instant.now())) runLocked(c);
            } catch (Exception e) {
                log.warn("judge check {} failed: {}", c.name(), SecretRedactor.global().redact(String.valueOf(e.getMessage())));
            }
        }
    }

    public static boolean due(Check c, Instant now) {
        Timestamp from = c.lastRunAt() != null ? c.lastRunAt() : c.createdAt();
        if (from == null) return false;
        var next = CronExpression.parse(c.cron()).next(from.toInstant().atZone(ZoneOffset.UTC));
        return next != null && !next.toInstant().isAfter(now);
    }

    private void runLocked(Check due) throws java.io.IOException {
        var lease = locks.tryLock("judge-check:" + due.tenant() + ":" + due.name(), owner, Instant.now(), lockAtMost);
        if (lease.isEmpty()) return;
        try {
            var fresh = store.find(due.tenant(), due.name());
            if (fresh.isEmpty() || !fresh.get().enabled() || !java.util.Objects.equals(fresh.get().lastRunAt(), due.lastRunAt())) return;
            runOnce(due.tenant(), "scheduler", fresh.get());
        } finally {
            locks.unlock(lease.get(), Instant.now());
        }
    }

    private ScorerSpec judgeScorer(String configPath, String scorer) throws java.io.IOException {
        var cfg = eval.prepare(workspace.resolve(configPath)).loaded().config();
        ScorerSpec spec = cfg.scorers().stream().filter(s -> s.effectiveName().equals(scorer)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no scorer named " + scorer + " in " + configPath));
        if (!"llm_judge".equals(spec.type())) throw new IllegalArgumentException("scorer " + scorer + " is not an LLM judge");
        return spec;
    }
}
