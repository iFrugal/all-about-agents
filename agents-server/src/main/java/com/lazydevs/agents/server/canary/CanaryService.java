package com.lazydevs.agents.server.canary;

import com.lazydevs.agents.api.store.JobLockStore;
import com.lazydevs.agents.api.store.ScheduleStore;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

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
import com.lazydevs.agents.eval.security.SecretRedactor;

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

    private static final int MAX_AT_ONCE = 4;
    private static final int MAX_ERROR = 300;

    /** How the last check ended: a drift verdict, FAILED, or STARTED while it runs (or when its server stopped before the end). */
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

    /** The same check is running already. */
    public static final class AlreadyRunning extends RuntimeException {
        AlreadyRunning(String name) {
            super("the check " + name + " is running already");
        }
    }

    /** A check that could not finish; the message is safe to show. */
    public static final class CheckFailed extends RuntimeException {
        CheckFailed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final ScheduleStore schedules;
    private final EvalService eval;
    private final ResultStore store;
    private final AlertSink alerts;
    private final Workspace workspace;
    private final JobLockStore locks;
    private final Duration lockAtMost;
    /** Names this server in the lock table. */
    private final String owner = hostName() + "/" + UUID.randomUUID().toString().substring(0, 8);
    private final Clock clock;
    private final Instant started;
    /** Checks that run on this server or wait for a thread of their own. */
    private final Set<String> here = ConcurrentHashMap.newKeySet();
    private final Set<JobLockStore.Lease> held = ConcurrentHashMap.newKeySet();
    private final Semaphore permits = new Semaphore(MAX_AT_ONCE);

    @Autowired
    public CanaryService(ScheduleStore schedules, EvalService eval, ResultStore store, AlertSink alerts, Workspace workspace,
                         JobLockStore locks, @Value("${agents.canary.lock-at-most:PT2H}") Duration lockAtMost) {
        this(schedules, eval, store, alerts, workspace, locks, lockAtMost, Clock.systemUTC());
    }

    CanaryService(ScheduleStore schedules, EvalService eval, ResultStore store, AlertSink alerts, Workspace workspace,
                  JobLockStore locks, Duration lockAtMost, Clock clock) {
        this.locks = locks;
        this.lockAtMost = lockAtMost;
        this.schedules = schedules;
        this.eval = eval;
        this.store = store;
        this.alerts = alerts;
        this.workspace = workspace;
        this.clock = clock;
        this.started = clock.instant();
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
                fromNow ? Timestamp.from(clock.instant()) : old.get().countsFrom(), null, null, null));
    }

    private static String webhook(String sent, String stored) {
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
        String key = key(tenant, s.name());
        if (!here.add(key)) throw new AlreadyRunning(s.name());
        try {
            JobLockStore.Lease lease = lock(key).orElseThrow(() -> new AlreadyRunning(s.name()));
            try {
                schedules.started(tenant, s.name(), clock.instant());
                return check(s);
            } finally {
                unlock(lease);
            }
        } finally {
            here.remove(key);
        }
    }

    private Outcome check(ScheduleStore.Schedule s) throws IOException {
        String tenant = s.tenant();
        try {
            String baselineId = store.baseline(tenant, s.baseline())
                    .orElseThrow(() -> new IllegalArgumentException("there is no baseline named '" + s.baseline() + "'"));
            ExperimentResult base = store.find(tenant, baselineId)
                    .orElseThrow(() -> new IllegalArgumentException("the run behind baseline '" + s.baseline() + "' no longer exists"));
            ExperimentResult r = eval.run(tenant, eval.prepare(workspace.resolve(s.configPath())), Runner.Listener.NONE);
            DriftDetector.Report rep = new DriftDetector(DriftDetector.Settings.DEFAULT).compare(base, r);
            boolean look = rep.alert() || rep.verdict() == DriftDetector.Verdict.INCONCLUSIVE;
            String alertId = look ? alerts.record(tenant, s.name(), r.id(), baselineId, rep, s.webhookUrl()) : null;
            schedules.finished(tenant, s.name(), rep.verdict().name(), null);
            log.info("canary {}: {}", s.name(), rep.headline());
            return new Outcome(r, rep, alertId);
        } catch (IOException | RuntimeException e) {
            String why = reason(e);
            schedules.finished(tenant, s.name(), CheckOutcome.FAILED.name(), why);
            log.warn("canary {} failed: {}", s.name(), why);
            if (e instanceof IOException || e instanceof IllegalArgumentException || e instanceof Metering.QuotaExceeded) throw e;
            throw new CheckFailed(why, e);
        }
    }

    /** One short line without secrets, and without the server's paths, which the message of an I/O error consists of. */
    private static String reason(Exception e) {
        String m = e instanceof IOException || e.getMessage() == null
                ? (e instanceof IOException ? "could not read the config or dataset" : e.getClass().getSimpleName()) : e.getMessage();
        m = SecretRedactor.global().redact(m.strip().replaceAll("\\s+", " "));
        return m.length() <= MAX_ERROR ? m : m.substring(0, MAX_ERROR - 3) + "...";
    }

    private Schedule of(ScheduleStore.Schedule s) {
        Instant next = s.enabled() ? next(s) : null;
        return new Schedule(s.name(), s.configPath(), s.baseline(), s.cron(), masked(s.webhookUrl()), s.enabled(), s.lastRunAt(),
                s.lastOutcome() == null ? null : CheckOutcome.valueOf(s.lastOutcome()), s.lastError(), next == null ? null : Timestamp.from(next));
    }

    /** The first cron time after the last attempt, or after the schedule was created, changed or turned on if that was later. */
    private Instant next(ScheduleStore.Schedule s) {
        Instant from = s.countsFrom() == null ? null : s.countsFrom().toInstant();
        if (s.lastRunAt() != null && (from == null || s.lastRunAt().toInstant().isAfter(from))) from = s.lastRunAt().toInstant();
        var next = CronExpression.parse(s.cron()).next((from == null ? started : from).atZone(ZoneOffset.UTC));
        return next == null ? null : next.toInstant();
    }

    /**
     * Ticks every 30 seconds and starts each enabled schedule of every tenant whose next cron time has passed. A server
     * that was down over one or more cron times runs the check once. Checks run on threads of their own, a few at a time,
     * so a slow one does not hold up the others; one that is still running is not started again.
     */
    @Scheduled(fixedDelayString = "${agents.canary.tick-ms:30000}", initialDelay = 10000)
    public void tick() {
        startDue();
    }

    List<Thread> startDue() {
        List<Thread> out = new ArrayList<>();
        for (ScheduleStore.Schedule s : schedules.enabled()) {
            try {
                Instant due = next(s);
                if (due == null || due.isAfter(clock.instant())) continue;
                String key = key(s.tenant(), s.name());
                if (here.add(key)) out.add(Thread.ofVirtual().name("canary-" + s.name()).start(() -> runDue(s, due, key)));
            } catch (RuntimeException e) {
                log.warn("canary {} was not started: {}", s.name(), reason(e));
            }
        }
        return out;
    }

    private void runDue(ScheduleStore.Schedule s, Instant due, String key) {
        try {
            permits.acquire();
            try {
                // While the check runs on another server its cron time stays due, and a later tick looks again.
                var lease = lock(key);
                if (lease.isEmpty()) return;
                try {
                    // Another server may have taken this cron time, or someone turned the schedule off while it waited.
                    if (schedules.claim(s.tenant(), s.name(), due, clock.instant())) {
                        check(s);
                    }
                } finally {
                    unlock(lease.get());
                }
            } finally {
                permits.release();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            // check() has recorded and logged its own failures; this is for a store that does not answer.
            log.debug("canary {} ended with {}", s.name(), Objects.toString(e.getMessage(), e.getClass().getSimpleName()));
        } finally {
            here.remove(key);
        }
    }

    private Optional<JobLockStore.Lease> lock(String key) {
        var lease = locks.tryLock("canary:" + key, owner, clock.instant(), lockAtMost);
        lease.ifPresent(held::add);
        return lease;
    }

    private void unlock(JobLockStore.Lease lease) {
        if (held.remove(lease)) locks.unlock(lease, clock.instant());
    }

    /** A server that is stopped during a check does not keep others from the next one until the lock runs out. */
    @PreDestroy
    void releaseLocks() {
        List.copyOf(held).forEach(this::unlock);
    }

    private static String key(String tenant, String name) {
        return tenant + "/" + name;
    }

    private static String hostName() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (java.io.IOException e) {
            return "server";
        }
    }

    public List<AlertSink.AlertRow> alerts(String tenant, int limit) {
        return alerts.recent(tenant, limit);
    }
}
