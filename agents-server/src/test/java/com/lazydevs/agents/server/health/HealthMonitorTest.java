package com.lazydevs.agents.server.health;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.lazydevs.agents.api.health.HealthCheck;

@ExtendWith(OutputCaptureExtension.class)
@Timeout(30)
class HealthMonitorTest {

    static final Duration LONG = Duration.ofSeconds(20);
    static final Duration SHORT = Duration.ofMillis(200);

    /** A check that counts its runs and does what the test says. */
    static final class Fake implements HealthCheck {
        final String name;
        final AtomicInteger runs = new AtomicInteger();
        volatile Callable<?> body = () -> null;

        Fake(String name) { this.name = name; }

        @Override public String name() { return name; }

        @Override public void check() throws Exception {
            runs.incrementAndGet();
            body.call();
        }
    }

    final Fake db = new Fake("database");

    HealthMonitor monitor(Duration timeout, Duration reuse, HealthCheck... checks) {
        return new HealthMonitor(List.of(checks), timeout, reuse);
    }

    static Callable<?> failing(String message) {
        return () -> { throw new IllegalStateException(message); };
    }

    static int count(CapturedOutput out, String text) {
        return out.getAll().split(java.util.regex.Pattern.quote(text), -1).length - 1;
    }

    @Test
    void manyRequestsAtOnceShareOneCheck() throws Exception {
        var release = new CountDownLatch(1);
        db.body = () -> { release.await(); return null; };
        var monitor = monitor(LONG, LONG, db);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var started = new CountDownLatch(500);
            List<Future<Map<String, Boolean>>> answers = new ArrayList<>();
            for (int i = 0; i < 500; i++) answers.add(pool.submit(() -> { started.countDown(); return monitor.check(); }));
            started.await();
            release.countDown();
            for (var a : answers) assertThat(a.get()).isEqualTo(Map.of("database", true));
        }
        assertThat(db.runs).hasValue(1);
    }

    @Test
    void aFreshResultIsReusedAndAnOldOneIsNot() throws Exception {
        var reuse = Duration.ofSeconds(1);
        var monitor = monitor(LONG, reuse, db);
        monitor.check();
        db.body = failing("gone");
        assertThat(monitor.check()).containsEntry("database", true);
        assertThat(db.runs).hasValue(1);
        Thread.sleep(reuse.plusMillis(50));
        assertThat(monitor.check()).containsEntry("database", false);
        assertThat(monitor.check()).containsEntry("database", false);
        assertThat(db.runs).hasValue(2);
    }

    @Test
    void aHungCheckIsDownWithinTheTimeoutNeverStartedTwiceAndRecoversWhenItEnds(CapturedOutput out) throws Exception {
        var release = new CountDownLatch(1);
        var interrupted = new AtomicInteger();
        db.body = () -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                interrupted.incrementAndGet();
            }
            return null;
        };
        var monitor = monitor(SHORT, LONG, db);
        long start = System.nanoTime();
        assertThat(monitor.check()).containsEntry("database", false);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(SHORT, SHORT.plusSeconds(5));

        // The deadline has passed, so nobody waits again, and the hung check stays the only one.
        start = System.nanoTime();
        for (int i = 0; i < 100; i++) assertThat(monitor.check()).containsEntry("database", false);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        assertThat(db.runs).hasValue(1);

        // Its late answer is not taken for an up, and is not reused either: a new check decides.
        db.body = () -> null;
        release.countDown();
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!monitor.check().get("database") && System.nanoTime() < until) Thread.sleep(5);
        assertThat(monitor.check()).containsEntry("database", true);
        assertThat(db.runs).hasValue(2);
        assertThat(interrupted).hasValue(0);
        assertThat(count(out, "is down")).isOne();
        assertThat(count(out, "is up again")).isOne();
    }

    @Test
    void oneFailingCheckIsReportedNextToTheOthers() {
        var queue = new Fake("queue");
        queue.body = failing("no");
        assertThat(monitor(LONG, LONG, db, queue).check()).containsExactly(Map.entry("database", true), Map.entry("queue", false));
    }

    @Test
    void severalHungChecksTakeOneTimeoutTogether() {
        var never = new CountDownLatch(1);
        var fakes = new HealthCheck[10];
        for (int i = 0; i < fakes.length; i++) {
            var f = new Fake("c" + i);
            f.body = () -> { never.await(); return null; };
            fakes[i] = f;
        }
        long start = System.nanoTime();
        assertThat(monitor(Duration.ofSeconds(1), LONG, fakes).check()).hasSize(10).doesNotContainValue(true);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        never.countDown();
    }

    @Test
    void checksWithTheSameNameAreUpOnlyTogether() {
        var other = new Fake("database");
        db.body = failing("no");
        assertThat(monitor(LONG, LONG, db, other).check()).isEqualTo(Map.of("database", false));
        assertThat(monitor(LONG, LONG, other, db).check()).isEqualTo(Map.of("database", false));
    }

    @Test
    void anErrorCountsAsDown() {
        db.body = () -> { throw new NoClassDefFoundError("driver"); };
        assertThat(monitor(LONG, LONG, db).check()).containsEntry("database", false);
    }

    @Test
    void aChangeIsLoggedOnceWithoutSecrets(CapturedOutput out) {
        String secret = "health-" + "check-" + "secret-value-1";
        com.lazydevs.agents.eval.security.SecretRedactor.global().register(secret);
        var monitor = monitor(LONG, Duration.ZERO, db);
        monitor.check();
        assertThat(out.getAll()).doesNotContain("Health check");

        db.body = failing("login failed\nfor " + secret);
        for (int i = 0; i < 5; i++) monitor.check();
        assertThat(count(out, "Health check \"database\" is down: java.lang.IllegalStateException: login failed for")).isOne();
        assertThat(count(out, "is down")).isOne();
        assertThat(out.getAll()).doesNotContain(secret);

        db.body = () -> null;
        for (int i = 0; i < 5; i++) monitor.check();
        assertThat(count(out, "Health check \"database\" is up again")).isOne();

        db.body = failing("again");
        monitor.check();
        assertThat(count(out, "is down")).isEqualTo(2);
    }
}
