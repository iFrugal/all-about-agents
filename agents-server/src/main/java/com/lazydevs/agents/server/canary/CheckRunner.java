package com.lazydevs.agents.server.canary;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.support.CronExpression;

import com.lazydevs.agents.api.store.JobLockStore;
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

    /** One check, run while its lock is held. */
    @FunctionalInterface
    public interface Work<T> {
        T run() throws IOException;
    }

    private final String kind;
    private final JobLockStore locks;
    private final Duration lockAtMost;
    private final Clock clock;
    private final Instant started;
    /** Names this server in the lock table. */
    private final String owner = hostName() + "/" + UUID.randomUUID().toString().substring(0, 8);
    /** Checks that run on this server or wait for a thread of their own. */
    private final Set<String> here = ConcurrentHashMap.newKeySet();
    private final Set<JobLockStore.Lease> held = ConcurrentHashMap.newKeySet();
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
            JobLockStore.Lease lease = lock(key).orElseThrow(() -> new AlreadyRunning(name));
            try {
                return work.run();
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
        if (!here.add(key)) return Optional.empty();
        return Optional.of(Thread.ofVirtual().name(kind + "-" + name).start(() -> {
            try {
                permits.acquire();
                try {
                    // While the check runs on another server its cron time stays due, and a later tick looks again.
                    var lease = lock(key);
                    if (lease.isEmpty()) return;
                    try {
                        work.run();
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

    /** A server that is stopped during a check does not keep others from the next one until the lock runs out. */
    public void releaseLocks() {
        List.copyOf(held).forEach(this::unlock);
    }

    private Optional<JobLockStore.Lease> lock(String key) {
        var lease = locks.tryLock(kind + ":" + key, owner, clock.instant(), lockAtMost);
        lease.ifPresent(held::add);
        return lease;
    }

    private void unlock(JobLockStore.Lease lease) {
        if (held.remove(lease)) locks.unlock(lease, clock.instant());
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
