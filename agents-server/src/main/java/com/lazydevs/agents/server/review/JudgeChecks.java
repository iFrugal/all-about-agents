package com.lazydevs.agents.server.review;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.JobLockStore;
import com.lazydevs.agents.api.store.JudgeCheckStore;
import com.lazydevs.agents.api.store.JudgeCheckStore.Check;
import com.lazydevs.agents.eval.config.ScorerSpec;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.server.canary.AlertSink;
import com.lazydevs.agents.server.canary.CanaryService;
import com.lazydevs.agents.server.canary.CheckRunner;
import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.service.Workspace;
import com.lazydevs.agents.server.tenancy.PlatformAudit;

/**
 * Scheduled judge drift checks. On each cron time an LLM judge scores the items people labeled again, with no cache
 * ({@link ReviewService#recheck}), and agreement is compared with the calibration before it. A fall in kappa larger
 * than the check's {@code maxDrop}, or a judge that could gate and no longer can, raises a JUDGE alert: the judge
 * model behind the same name has changed how it grades.
 *
 * <p>When a check runs follows the same rules as for {@link CanaryService} ({@link CheckRunner}): first at its next cron
 * time, never twice at once, and an attempt uses up its cron time however it ends. A judge that could not answer has not
 * disagreed, so such a check fails with its reason and raises no alert.
 */
@Service
public class JudgeChecks {

    private static final Logger log = LoggerFactory.getLogger(JudgeChecks.class);
    static final double DEFAULT_MAX_DROP = 0.1;

    /**
     * What a person decides about a check. {@code maxDrop} is 0.1 when null. A {@code webhookUrl} that is null keeps the
     * stored one, and an empty one removes it.
     */
    public record Settings(String name, String configPath, String scorer, String cron, String webhookUrl, Double maxDrop, boolean enabled) {}

    public record Outcome(ReviewService.Calibration calibration, Double previousKappa, boolean alert, String headline, String alertId) {}

    private final JudgeCheckStore store;
    private final ReviewService reviews;
    private final EvalService eval;
    private final Workspace workspace;
    private final AlertSink alerts;
    private final PlatformAudit audit;
    private final CheckRunner runner;

    @Autowired
    public JudgeChecks(JudgeCheckStore store, ReviewService reviews, EvalService eval, Workspace workspace, AlertSink alerts, PlatformAudit audit,
                       JobLockStore locks, @Value("${agents.judge-checks.lock-at-most:PT2H}") Duration lockAtMost) {
        this(store, reviews, eval, workspace, alerts, audit, new CheckRunner("judge-check", locks, lockAtMost, Clock.systemUTC()));
    }

    JudgeChecks(JudgeCheckStore store, ReviewService reviews, EvalService eval, Workspace workspace, AlertSink alerts, PlatformAudit audit,
                CheckRunner runner) {
        this.store = store;
        this.reviews = reviews;
        this.eval = eval;
        this.workspace = workspace;
        this.alerts = alerts;
        this.audit = audit;
        this.runner = runner;
    }

    /**
     * Creates or changes a check. What is known about its runs is kept. A new check, one that is turned on again and one
     * with a new cron count from now, so none of them runs before its next cron time.
     */
    public Check put(String tenant, String actor, Settings s) throws IOException {
        if (s.name() == null || !s.name().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")) throw new IllegalArgumentException("name: letters, digits, '.', '_' and '-'");
        if (s.configPath() == null || s.scorer() == null || s.cron() == null) throw new IllegalArgumentException("config, scorer and cron are required");
        CronExpression.parse(s.cron());
        double drop = s.maxDrop() == null ? DEFAULT_MAX_DROP : s.maxDrop();
        if (drop < 0 || drop > 2) throw new IllegalArgumentException("maxDrop must be between 0 and 2");
        Optional<Check> old = store.find(tenant, s.name());
        // A check can always be turned off, even when what it points to has gone since.
        boolean turnedOff = !s.enabled() && old.isPresent();
        boolean sameJudge = old.isPresent() && s.configPath().equals(old.get().configPath()) && s.scorer().equals(old.get().scorer());
        if (!turnedOff || !sameJudge) judgeScorer(eval.prepare(workspace.resolve(s.configPath())), s.scorer());
        String stored = old.map(Check::webhookUrl).orElse(null);
        String webhook = CanaryService.webhook(s.webhookUrl(), stored);
        if (webhook != null && (!turnedOff || !webhook.equals(stored))) alerts.checkWebhook(webhook);
        boolean fromNow = old.isEmpty() || (s.enabled() && !old.get().enabled()) || !s.cron().equals(old.get().cron());
        store.put(new Check(tenant, s.name(), s.configPath(), s.scorer(), s.cron(), webhook, drop, s.enabled(), null,
                fromNow ? Timestamp.from(runner.now()) : old.get().countsFrom(), null, null, null));
        audit.record(tenant, actor, "judge-check.put", s.name(), Json.object().put("config", s.configPath()).put("scorer", s.scorer())
                .put("cron", s.cron()).put("webhook", webhook != null).put("enabled", s.enabled()));
        return store.find(tenant, s.name()).orElseThrow();
    }

    public List<Check> list(String tenant) {
        return store.list(tenant).stream().map(this::shown).toList();
    }

    public Optional<Check> find(String tenant, String name) {
        return store.find(tenant, name).map(this::shown);
    }

    /** A check that its server did not finish, because it died, says so once the lock on it has run out. */
    private Check shown(Check c) {
        if (!unfinished(c) || !runner.cutOff(c.tenant(), c.name(), c.lastRunAt())) return c;
        return new Check(c.tenant(), c.name(), c.configPath(), c.scorer(), c.cron(), c.webhookUrl(), c.maxDrop(), c.enabled(), c.createdAt(),
                c.countsFrom(), c.lastRunAt(), null, CheckRunner.CUT_OFF);
    }

    private static boolean unfinished(Check c) {
        return c.lastRunAt() != null && c.lastKappa() == null && c.lastError() == null;
    }

    public boolean delete(String tenant, String actor, String name) {
        boolean gone = store.delete(tenant, name);
        if (gone) audit.record(tenant, actor, "judge-check.delete", name, Json.object());
        return gone;
    }

    /** When the check runs next, or null when it is off. */
    public Instant next(Check c) {
        return c.enabled() ? runner.next(c.cron(), c.countsFrom(), c.lastRunAt()) : null;
    }

    /** Runs a check now, whatever its cron says, and records how it ended. */
    public Outcome runNow(String tenant, String actor, String name) throws IOException {
        Check c = store.find(tenant, name).orElseThrow(() -> new IllegalArgumentException("there is no check named '" + name + "'"));
        audit.record(tenant, actor, "judge-check.run", name, Json.object().put("config", c.configPath()).put("scorer", c.scorer()));
        return runner.runNow(tenant, name, () -> {
            store.started(tenant, name, runner.now());
            return check(c, actor);
        });
    }

    private Outcome check(Check c, String actor) throws IOException {
        String tenant = c.tenant();
        try {
            var prepared = eval.prepare(workspace.resolve(c.configPath()));
            ScorerSpec spec = judgeScorer(prepared, c.scorer());
            String key = ReviewService.judgeKey(spec, prepared.loaded().config().judgeOrDefault());
            Double before = reviews.latest(tenant, key).filter(k -> k.n() > 0).map(ReviewService.Calibration::kappa).orElse(null);
            boolean gated = reviews.latest(tenant, key).map(ReviewService.Calibration::canGate).orElse(false);
            var now = reviews.recheck(tenant, actor, prepared, c.scorer(), eval.uncachedJudge(), runner::checkNotStopped);
            if (now.n() == 0) {
                store.finished(tenant, c.name(), null, "no labeled items for this judge yet: label some in Reviews first");
                return new Outcome(now, before, false, null, null);
            }
            boolean lostGate = gated && !now.canGate();
            boolean drifted = before != null && (before - now.kappa() > c.maxDrop() || lostGate);
            String headline = null, alertId = null;
            if (drifted) {
                headline = "Judge %s agrees less with reviewers: kappa %.2f, was %.2f, on %d labeled items%s".formatted(
                        c.scorer(), now.kappa(), before, now.n(), lostGate ? ". It no longer gates releases" : "");
                var detail = Json.object().put("judgeKey", key).put("kappa", now.kappa()).put("previousKappa", before)
                        .put("n", now.n()).put("accuracy", now.accuracy()).put("canGate", now.canGate()).put("maxDrop", c.maxDrop());
                alertId = alerts.recordJudge(tenant, c.name(), headline, detail, c.webhookUrl());
            }
            store.finished(tenant, c.name(), now.kappa(), null);
            log.info("judge check {}: kappa {}{}", c.name(), now.kappa(), drifted ? ", DRIFT" : "");
            return new Outcome(now, before, drifted, headline, alertId);
        } catch (IOException | RuntimeException e) {
            String why = CheckRunner.reason(e);
            if (!runner.stopping()) store.finished(tenant, c.name(), null, why);
            log.warn("judge check {} failed: {}", c.name(), why);
            if (e instanceof IOException || e instanceof IllegalArgumentException || e instanceof CheckRunner.CheckFailed) throw e;
            throw new CheckRunner.CheckFailed(why, e);
        }
    }

    /** Starts each enabled check of every tenant whose next cron time has passed. A server that was down over several of them runs it once. */
    @Scheduled(fixedDelayString = "${agents.judge-checks.tick-ms:60000}", initialDelayString = "${agents.judge-checks.tick-ms:60000}")
    public void tick() {
        startDue();
    }

    List<Thread> startDue() {
        List<Thread> out = new ArrayList<>();
        for (Check c : store.enabled()) {
            try {
                Instant due = next(c);
                if (due == null || due.isAfter(runner.now())) continue;
                // Another server may have taken this cron time, or someone turned the check off while it waited.
                runner.start(c.tenant(), c.name(), () -> store.claim(c.tenant(), c.name(), due, runner.now()) ? check(c, "scheduler") : null)
                        .ifPresent(out::add);
            } catch (RuntimeException e) {
                log.warn("judge check {} was not started: {}", c.name(), CheckRunner.reason(e));
            }
        }
        return out;
    }

    @PreDestroy
    void stop() {
        runner.stop((tenant, name) -> store.find(tenant, name).filter(JudgeChecks::unfinished)
                .ifPresent(c -> store.finished(tenant, name, null, CheckRunner.CUT_OFF)));
    }

    private static ScorerSpec judgeScorer(EvalService.Prepared p, String scorer) {
        ScorerSpec spec = p.loaded().config().scorers().stream().filter(s -> s.effectiveName().equals(scorer)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("the config has no scorer named " + scorer));
        if (!"llm_judge".equals(spec.type())) throw new IllegalArgumentException("scorer " + scorer + " is not an LLM judge");
        return spec;
    }
}
