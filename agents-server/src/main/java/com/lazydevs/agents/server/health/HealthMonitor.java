package com.lazydevs.agents.server.health;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.lazydevs.agents.api.health.HealthCheck;
import com.lazydevs.agents.eval.security.SecretRedactor;

/**
 * Runs the {@link HealthCheck}s for an endpoint that anyone may call as often as they like. However many requests arrive,
 * each check runs at most once at a time, its result is reused for a moment, and nobody waits longer than the timeout.
 */
@Component
public class HealthMonitor {

    private static final Logger log = LoggerFactory.getLogger(HealthMonitor.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(3);
    private static final Duration REUSE = Duration.ofSeconds(2);
    private static final int MAX_REASON = 300;

    private final List<Probe> probes;
    private final long timeoutNanos;
    private final long reuseNanos;

    @Autowired
    public HealthMonitor(ObjectProvider<HealthCheck> checks) {
        this(checks.orderedStream().toList(), TIMEOUT, REUSE);
    }

    HealthMonitor(List<HealthCheck> checks, Duration timeout, Duration reuse) {
        this.probes = checks.stream().map(Probe::new).toList();
        this.timeoutNanos = timeout.toNanos();
        this.reuseNanos = reuse.toNanos();
    }

    /** Whether each check is up, by name. Checks that share a name are up together or not at all. */
    public Map<String, Boolean> check() {
        // Start them all before waiting for any, so that the wait is one timeout and not one per check.
        List<Run> runs = probes.stream().map(Probe::currentRun).toList();
        var up = new LinkedHashMap<String, Boolean>();
        for (int i = 0; i < runs.size(); i++) {
            up.merge(probes.get(i).name, probes.get(i).await(runs.get(i)), Boolean::logicalAnd);
        }
        return up;
    }

    private static final class Run {
        final long started = System.nanoTime();
        final CompletableFuture<Boolean> result = new CompletableFuture<>();
        /** When the result stops being reused. Set before the result. */
        volatile long reusableUntil;
    }

    private final class Probe {
        final String name;
        private final HealthCheck check;
        /** The latest run, finished or not, and what was last logged. Both guarded by this. */
        private Run latest;
        private boolean up = true;

        Probe(HealthCheck check) {
            this.name = check.name();
            this.check = check;
        }

        /** The run in flight, or the last one while its result is fresh, or a new one. */
        synchronized Run currentRun() {
            if (latest != null && (!latest.result.isDone() || latest.reusableUntil - System.nanoTime() > 0)) return latest;
            var run = new Run();
            // The new thread cannot finish the run before it is the latest: that takes the lock held here.
            Thread.ofVirtual().name("health-" + name).start(() -> run(run));
            latest = run;
            return run;
        }

        private void run(Run run) {
            Throwable failure = null;
            try {
                check.check();
            } catch (Throwable t) {
                failure = t;
            }
            finish(run, failure);
        }

        private synchronized void finish(Run run, Throwable failure) {
            long now = System.nanoTime();
            // Too late counts as down: the callers were told so. It is not reused, so the next request looks again at once.
            boolean late = now - run.started >= timeoutNanos;
            run.reusableUntil = late ? now : now + reuseNanos;
            boolean nowUp = failure == null && !late;
            try {
                record(nowUp, failure == null ? tooSlow() : reason(failure));
            } finally {
                run.result.complete(nowUp); // whatever happens above, or this check would never run again
            }
        }

        /**
         * Waits until the run's deadline, which counts from its start: a request that joins a hung check is answered at once.
         * The check is left running, never interrupted, because an interrupt makes H2 close its database file.
         */
        boolean await(Run run) {
            try {
                return run.result.get(Math.max(0, run.started + timeoutNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                return timedOut(run);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } catch (ExecutionException e) {
                throw new IllegalStateException(e); // never completed exceptionally
            }
        }

        private synchronized boolean timedOut(Run run) {
            if (run.result.isDone()) return run.result.join();
            // Still running, so still the latest.
            record(false, tooSlow());
            return false;
        }

        /** One line when it goes down and one when it is back, not one per probe. */
        private void record(boolean nowUp, String reason) {
            if (up && !nowUp) log.warn("Health check \"{}\" is down: {}", name, reason);
            if (!up && nowUp) log.info("Health check \"{}\" is up again", name);
            up = nowUp;
        }

        private String tooSlow() {
            return "no answer within " + TimeUnit.NANOSECONDS.toMillis(timeoutNanos) + " ms";
        }
    }

    private static String reason(Throwable t) {
        String text = SecretRedactor.global().redact(t.toString()).replaceAll("\\s+", " ");
        return text.length() <= MAX_REASON ? text : text.substring(0, MAX_REASON) + "...";
    }
}
