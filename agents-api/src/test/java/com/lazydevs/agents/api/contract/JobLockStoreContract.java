package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.JobLockStore;

/** What every {@link JobLockStore} must do. Two stores on one database stand for two servers. */
public abstract class JobLockStoreContract {

    /** Two stores that share one database. */
    protected abstract List<JobLockStore> twoServers();

    static final Instant T0 = Instant.parse("2026-12-23T00:00:00Z").truncatedTo(ChronoUnit.MILLIS);

    @Test
    void oneServerHoldsALockUntilItIsReleasedOrExpires() {
        var servers = twoServers();
        JobLockStore a = servers.get(0), b = servers.get(1);
        var lease = a.tryLock("canary:t1:nightly", "server-a", T0, Duration.ofMinutes(10)).orElseThrow();
        assertThat(lease.owner()).isEqualTo("server-a");
        assertThat(b.tryLock("canary:t1:nightly", "server-b", T0.plusSeconds(5), Duration.ofMinutes(10))).isEmpty();
        assertThat(b.tryLock("canary:t1:other", "server-b", T0.plusSeconds(5), Duration.ofMinutes(10))).isPresent();

        a.unlock(lease, T0.plusSeconds(30));
        var next = b.tryLock("canary:t1:nightly", "server-b", T0.plusSeconds(31), Duration.ofMinutes(10)).orElseThrow();
        // A stale unlock from the first holder does not release the second holder's lock.
        a.unlock(lease, T0.plusSeconds(32));
        assertThat(a.tryLock("canary:t1:nightly", "server-a", T0.plusSeconds(33), Duration.ofMinutes(10))).isEmpty();

        // A holder that died is taken over once its time is up.
        assertThat(a.tryLock("canary:t1:nightly", "server-a", next.until().plusMillis(1), Duration.ofMinutes(10))).isPresent();
    }

    /** Linux clocks count nanoseconds and databases keep microseconds, so what is stored is not what was passed in. */
    @Test
    void aLockTakenWithAFinerClockThanTheDatabaseKeepsIsReleased() {
        JobLockStore a = twoServers().get(0);
        Instant now = T0.plusNanos(123_456_789);
        var lease = a.tryLock("fine-clock", "server-a", now, Duration.ofMinutes(10)).orElseThrow();
        a.unlock(lease, now.plusNanos(1_001));
        assertThat(a.tryLock("fine-clock", "server-a", now.plusNanos(1_001), Duration.ofMinutes(10))).isPresent();
    }

    @Test
    void exactlyOneOfManyConcurrentAttemptsWins() throws Exception {
        var servers = twoServers();
        int n = 16;
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(n)) {
            List<Future<Boolean>> tries = new java.util.ArrayList<>();
            for (int i = 0; i < n; i++) {
                JobLockStore s = servers.get(i % 2);
                String owner = "server-" + i;
                tries.add(pool.submit(() -> {
                    start.await();
                    return s.tryLock("race", owner, T0, Duration.ofMinutes(5)).isPresent();
                }));
            }
            start.countDown();
            int won = 0;
            for (var f : tries) if (f.get()) won++;
            assertThat(won).isEqualTo(1);
        }
    }
}
