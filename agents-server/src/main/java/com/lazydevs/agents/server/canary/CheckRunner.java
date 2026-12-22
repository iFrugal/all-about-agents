package com.lazydevs.agents.server.canary;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.BiConsumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.support.CronExpression;

import com.lazydevs.agents.api.store.JobLockStore;
import com.lazydevs.agents.eval.limit.RateLimitWait;
import com.lazydevs.agents.eval.security.SecretRedactor;

/**
 * The rules every kind of scheduled check follows. A check runs first at its next cron time. Due checks run on threads of
 * their own, a few at a time, so a slow one does not hold up the others. One that is running is not started again, here or
 * on another server: its server holds a lock on it, which runs out in case that server died.
 */
public final class CheckRunner {

    private static final Logger log = LoggerFactory.getLogger(CheckRunner.class);

    private static final int MAX_AT_ONCE = 4;
    private static final int MAX_ERROR = 300;

    /** The same check is running already. */
    public static final class AlreadyRunning extends RuntimeException {
        AlreadyRunning(String name) {
            super("the check " + name + " is running already");
        }
    }

    /** A check that could not finish; the message is safe to show. */
    public static class CheckFailed extends RuntimeException {
        public CheckFailed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** What a check that was cut off by a stop or a crash of its server shows as its error. */
    public static final String CUT_OFF = "the server stopped before the check finished";

    /** This server is being stopped, so a check on it draws no conclusion any more. */
    public static final class Stopped extends CheckFailed {
        Stopped() {
            super(CUT_OFF, null);
        }
    }

    /** One check, run while its lock is held. */
    @FunctionalInterface
    public interface Work<T> {
        T run() throws IOException;
    }

    private record Check(String tenant, String name) {}

    private final String kind;
    private final JobLockStore locks;
    private final Duration lockAtMost;
    private final Clock clock;
    private final Instant started;
    /** Names this server in the lock table. */
    private final String owner = hostName() + "/" + UUID.randomUUID().toString().substring(0, 8);
    /** Checks that run on this server or wait for a thread of their own. */
    private final Set<String> here = ConcurrentHashMap.newKeySet();
    private final Map<JobLockStore.Lease, Check> held = new ConcurrentHashMap<>();
    private volatile boolean stopping;
    private final Semaphore permits = new Semaphore(MAX_AT_ONCE);

    /** @param kind names the locks and threads, so that checks of two kinds may share a name */
    public CheckRunner(String kind, JobLockStore locks, Duration lockAtMost, Clock clock) {
        this.kind = kind;
        this.locks = locks;
        this.lockAtMost = lockAtMost;
        this.clock = clock;
        this.started = clock.instant();
    }

    public Instant now() {
        return clock.instant();
    }

    /** The first cron time after the last attempt, or after the check was created, changed or turned on ({@code countsFrom}) if that was later. */
    public Instant next(String cron, Timestamp countsFrom, Timestamp lastRunAt) {
        Instant from = countsFrom == null ? null : countsFrom.toInstant();
        if (lastRunAt != null && (from == null || lastRunAt.toInstant().isAfter(from))) from = lastRunAt.toInstant();
        var next = CronExpression.parse(cron).next((from == null ? started : from).atZone(ZoneOffset.UTC));
        return next == null ? null : next.toInstant();
    }

    /** Runs a check on the caller's thread, or refuses because it is running. */
    public <T> T runNow(String tenant, String name, Work<T> work) throws IOException {
        String key = key(tenant, name);
        if (!here.add(key)) throw new AlreadyRunning(name);
        try {
            JobLockStore.Lease lease = lock(tenant, name).orElseThrow(() -> new AlreadyRunning(name));
            try {
                return run(work);
            } finally {
                unlock(lease);
            }
        } finally {
            here.remove(key);
        }
    }

    /**
     * Runs a due check on a thread of its own, unless it is running. {@code work} must claim the cron time in the store
     * before it spends anything, because another server may have taken it while this one waited.
     */
    public Optional<Thread> start(String tenant, String name, Work<?> work) {
        String key = key(tenant, name);
        if (stopping || !here.add(key)) return Optional.empty();
        return Optional.of(Thread.ofVirtual().name(kind + "-" + name).start(() -> {
            try {
                permits.acquire();
                try {
                    // While the check runs on another server its cron time stays due, and a later tick looks again.
                    var lease = lock(tenant, name);
                    if (lease.isEmpty()) return;
                    try {
                        run(work);
                    } finally {
                        unlock(lease.get());
                    }
                } finally {
                    permits.release();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException e) {
                // A check records and logs its own failures; this is for a store that does not answer.
                log.debug("{} {} ended with {}", kind, name, Objects.toString(e.getMessage(), e.getClass().getSimpleName()));
            } finally {
                here.remove(key);
            }
        }));
    }

    /** One short line without secrets, and without the server's paths, which the message of an I/O error consists of. */
    public static String reason(Exception e) {
        String m = e instanceof IOException ? "could not read the config or dataset"
                : e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        m = SecretRedactor.global().redact(m.strip().replaceAll("\\s+", " "));
        return m.length() <= MAX_ERROR ? m : m.substring(0, MAX_ERROR - 3) + "...";
    }

    /** Runs a check. Once the server stops, no model call inside waits for a rate limit any longer. */
    private <T> T run(Work<T> work) throws IOException {
        checkNotStopped();
        return RateLimitWait.until(() -> stopping).call(work::run);
    }

    /**
     * A check calls this before it stores or sends what it measured: once its server is being stopped its calls fail or are
     * cut short, and that must not look like a drop.
     */
    public void checkNotStopped() {
        if (stopping) throw new Stopped();
    }

    /** Whether this server is being stopped. How its checks ended is recorded by then, and may be another server's business. */
    public boolean stopping() {
        return stopping;
    }

    /**
     * Stops the checks of this server. {@code cutOff} records that one was running, with its tenant and name. Their locks
     * are given back, so that other servers need not wait for the next check until they run out.
     */
    public void stop(BiConsumer<String, String> cutOff) {
        stopping = true;
        Map.copyOf(held).forEach((lease, c) -> {
            try {
                cutOff.accept(c.tenant(), c.name());
            } catch (RuntimeException e) {
                log.warn("{} {} was not marked as cut off: {}", kind, c.name(), reason(e));
            }
            unlock(lease);
        });
    }

    /** Whether a check that started at {@code lastRunAt} and has no outcome was cut off: its server's lock on it has run out. */
    public boolean cutOff(String tenant, String name, Timestamp lastRunAt) {
        return lastRunAt != null && !here.contains(key(tenant, name)) && lastRunAt.toInstant().plus(lockAtMost).isBefore(clock.instant());
    }

    private Optional<JobLockStore.Lease> lock(String tenant, String name) {
        var lease = locks.tryLock(kind + ":" + key(tenant, name), owner, clock.instant(), lockAtMost);
        lease.ifPresent(l -> held.put(l, new Check(tenant, name)));
        return lease;
    }

    private void unlock(JobLockStore.Lease lease) {
        if (held.remove(lease) != null) locks.unlock(lease, clock.instant());
    }

    private static String key(String tenant, String name) {
        return tenant + "/" + name;
    }

    private static String hostName() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            return "server";
        }
    }
}
