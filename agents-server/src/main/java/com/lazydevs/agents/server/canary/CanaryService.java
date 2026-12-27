package com.lazydevs.agents.server.canary;

import com.lazydevs.agents.api.store.JobLockStore;
import com.lazydevs.agents.api.store.ScheduleStore;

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

import com.lazydevs.agents.server.platform.Metering;
import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.service.Workspace;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.run.Runner;

/**
 * Scheduled canaries: each schedule reruns a canary config on its cron against a pinned agent version and
 * compares it with its baseline. A drop is recorded as an alert, labelled internal, judge or external, and sent. A rise
 * is not: it is shown on the run and in the comparison, and an alert means that someone should look. A check with too
 * many errors to tell is recorded and sent too, because otherwise a canary that stopped working would look like good news.
 * The scheduler goes through the same service as every other client.
 *
 * <p>An attempt uses up its cron time, however it ends: it is claimed in the store before the first model call, so a
 * check that fails waits for its next time instead of spending money every 30 seconds, and of several servers one runs
 * it. How the last attempt ended is stored on the schedule.
 *
 * <p>While a check runs, its server also holds a lock on it, so that neither the next cron time nor "Run now" starts it
 * again on another server. The lock runs out after {@code agents.canary.lock-at-most} in case its server died.
 */
@Service
public class CanaryService {

    private static final Logger log = LoggerFactory.getLogger(CanaryService.class);

    /**
     * How the last check ended: a drift verdict, FAILED, or STARTED while it runs. One that its server did not finish is
     * FAILED too: at once when the server was stopped, and when the lock on it has run out when the server died.
     */
    public enum CheckOutcome { STARTED, FAILED, NONE, DROPPED, IMPROVED, INCONCLUSIVE }

    /** Stands for the part of a webhook's address that is not shown. */
    private static final String HIDDEN = "***";

    /**
     * What a person decides about a schedule. A {@code webhookUrl} that is null, or the masked form that {@link #list}
     * returns, keeps the stored one; an empty one removes it.
     */
    public record Settings(String name, String configPath, String baseline, String cron, String webhookUrl, boolean enabled) {}

    /** {@code webhookUrl} is masked, because it is often a credential. {@code lastError} is set when the last check failed; {@code nextRunAt} is null when the schedule is off. */
    public record Schedule(String name, String configPath, String baseline, String cron, String webhookUrl, boolean enabled,
                           Timestamp lastRunAt, CheckOutcome lastOutcome, String lastError, Timestamp nextRunAt) {}

    public record Outcome(ExperimentResult result, DriftDetector.Report report, String alertId) {}

    private final ScheduleStore schedules;
    private final EvalService eval;
    private final ResultStore store;
    private final AlertSink alerts;
    private final Workspace workspace;
    private final CheckRunner runner;

    @Autowired
    public CanaryService(ScheduleStore schedules, EvalService eval, ResultStore store, AlertSink alerts, Workspace workspace,
                         JobLockStore locks, @Value("${agents.canary.lock-at-most:PT2H}") Duration lockAtMost) {
        this(schedules, eval, store, alerts, workspace, locks, lockAtMost, Clock.systemUTC());
    }

    CanaryService(ScheduleStore schedules, EvalService eval, ResultStore store, AlertSink alerts, Workspace workspace,
                  JobLockStore locks, Duration lockAtMost, Clock clock) {
        this.runner = new CheckRunner("canary", locks, lockAtMost, clock);
        this.schedules = schedules;
        this.eval = eval;
        this.store = store;
        this.alerts = alerts;
        this.workspace = workspace;
    }

    /**
     * Creates or changes a schedule. What is known about its checks is kept. A new schedule, one that is turned on again
     * and one with a new cron count from now, so none of them runs before its next cron time.
     */
    public void upsert(String tenant, Settings s) throws IOException {
        Optional<ScheduleStore.Schedule> old = find(tenant, s.name());
        CronExpression.parse(s.cron());
        // A schedule can always be turned off, even when what it points to has gone since.
        boolean turnedOff = !s.enabled() && old.isPresent();
        if (!turnedOff || !s.configPath().equals(old.get().configPath())) workspace.resolve(s.configPath());
        if ((!turnedOff || !s.baseline().equals(old.get().baseline())) && store.baseline(tenant, s.baseline()).isEmpty()) {
            throw new IllegalArgumentException("there is no baseline named '" + s.baseline() + "'. Set it on an eval run first");
        }
        String stored = old.map(ScheduleStore.Schedule::webhookUrl).orElse(null);
        String webhook = webhook(s.webhookUrl(), stored);
        if (webhook != null && (!turnedOff || !webhook.equals(stored))) alerts.checkWebhook(webhook);
        boolean fromNow = old.isEmpty() || (s.enabled() && !old.get().enabled()) || !s.cron().equals(old.get().cron());
        schedules.put(new ScheduleStore.Schedule(tenant, s.name(), s.configPath(), s.baseline(), s.cron(), webhook, s.enabled(),
                fromNow ? Timestamp.from(runner.now()) : old.get().countsFrom(), null, null, null));
    }

    /** The webhook to store: {@code sent}, or what is stored when it is null or the masked form of that, or null when it is empty. */
    public static String webhook(String sent, String stored) {
        if (sent == null || (stored != null && sent.strip().equals(masked(stored)))) return stored;
        if (sent.isBlank()) return null;
        if (sent.strip().endsWith(HIDDEN)) throw new IllegalArgumentException("part of this webhook is hidden. Enter its full address");
        return sent.strip();
    }

    /** Scheme and host of a webhook. Its path and query often hold a secret, and so may anything else in it. */
    static String masked(String webhook) {
        if (webhook == null || webhook.isBlank()) return null;
        try {
            var u = java.net.URI.create(webhook.strip());
            if (u.getScheme() != null && u.getHost() != null) {
                return u.getScheme() + "://" + u.getHost() + (u.getPort() < 0 ? "" : ":" + u.getPort()) + "/" + HIDDEN;
            }
        } catch (IllegalArgumentException e) {
            // Not a URL: another channel's own kind of address.
        }
        return HIDDEN;
    }

    public List<Schedule> list(String tenant) {
        return schedules.list(tenant).stream().map(this::of).toList();
    }

    private Optional<ScheduleStore.Schedule> find(String tenant, String name) {
        return schedules.list(tenant).stream().filter(s -> s.name().equals(name)).findFirst();
    }

    /** Runs a check now, whatever its cron says, and records how it ended. */
    public Outcome runNow(String tenant, String name) throws IOException {
        ScheduleStore.Schedule s = find(tenant, name).orElseThrow(() -> new IllegalArgumentException("there is no check named '" + name + "'"));
        return runner.runNow(tenant, s.name(), () -> {
            schedules.started(tenant, s.name(), runner.now());
            return check(s);
        });
    }

    private Outcome check(ScheduleStore.Schedule s) throws IOException {
        String tenant = s.tenant();
        try {
            String baselineId = store.baseline(tenant, s.baseline())
                    .orElseThrow(() -> new IllegalArgumentException("there is no baseline named '" + s.baseline() + "'"));
            ExperimentResult base = store.find(tenant, baselineId)
                    .orElseThrow(() -> new IllegalArgumentException("the run behind baseline '" + s.baseline() + "' no longer exists"));
            var run = eval.execute(tenant, eval.prepare(workspace.resolve(s.configPath())), Runner.Listener.NONE, List.of(), Instant.now());
            runner.checkNotStopped();
            eval.save(tenant, run);
            ExperimentResult r = run.result();
            DriftDetector.Report rep = new DriftDetector(DriftDetector.Settings.DEFAULT).compare(base, r);
            boolean look = rep.alert() || rep.verdict() == DriftDetector.Verdict.INCONCLUSIVE;
            String alertId = look ? alerts.record(tenant, s.name(), r.id(), baselineId, rep, s.webhookUrl()) : null;
            schedules.finished(tenant, s.name(), rep.verdict().name(), null);
            log.info("canary {}: {}", s.name(), rep.headline());
            return new Outcome(r, rep, alertId);
        } catch (IOException | RuntimeException e) {
            String why = CheckRunner.reason(e);
            if (!runner.stopping()) schedules.finished(tenant, s.name(), CheckOutcome.FAILED.name(), why);
            log.warn("canary {} failed: {}", s.name(), why);
            if (e instanceof IOException || e instanceof IllegalArgumentException || e instanceof Metering.QuotaExceeded
                    || e instanceof CheckRunner.CheckFailed) throw e;
            throw new CheckRunner.CheckFailed(why, e);
        }
    }

    private Schedule of(ScheduleStore.Schedule s) {
        Instant next = s.enabled() ? next(s) : null;
        CheckOutcome last = s.lastOutcome() == null ? null : CheckOutcome.valueOf(s.lastOutcome());
        boolean cutOff = last == CheckOutcome.STARTED && runner.cutOff(s.tenant(), s.name(), s.lastRunAt());
        return new Schedule(s.name(), s.configPath(), s.baseline(), s.cron(), masked(s.webhookUrl()), s.enabled(), s.lastRunAt(),
                cutOff ? CheckOutcome.FAILED : last, cutOff ? CheckRunner.CUT_OFF : s.lastError(), next == null ? null : Timestamp.from(next));
    }

    private Instant next(ScheduleStore.Schedule s) {
        return runner.next(s.cron(), s.countsFrom(), s.lastRunAt());
    }

    /**
     * Ticks every 30 seconds and starts each enabled schedule of every tenant whose next cron time has passed. A server
     * that was down over one or more cron times runs the check once. Checks run on threads of their own, a few at a time,
     * so a slow one does not hold up the others; one that is still running is not started again.
     */
    @Scheduled(fixedDelayString = "${agents.canary.tick-ms:30000}", initialDelayString = "${agents.canary.tick-ms:30000}")
    public void tick() {
        startDue();
    }

    List<Thread> startDue() {
        List<Thread> out = new ArrayList<>();
        for (ScheduleStore.Schedule s : schedules.enabled()) {
            try {
                Instant due = next(s);
                if (due == null || due.isAfter(runner.now())) continue;
                // Another server may have taken this cron time, or someone turned the schedule off while it waited.
                runner.start(s.tenant(), s.name(), () -> schedules.claim(s.tenant(), s.name(), due, runner.now()) ? check(s) : null).ifPresent(out::add);
            } catch (RuntimeException e) {
                log.warn("canary {} was not started: {}", s.name(), CheckRunner.reason(e));
            }
        }
        return out;
    }

    @PreDestroy
    void stop() {
        runner.stop((tenant, name) -> find(tenant, name).filter(s -> CheckOutcome.STARTED.name().equals(s.lastOutcome()))
                .ifPresent(s -> schedules.finished(tenant, name, CheckOutcome.FAILED.name(), CheckRunner.CUT_OFF)));
    }

    public List<AlertSink.AlertRow> alerts(String tenant, int limit) {
        return alerts.recent(tenant, limit);
    }
}
