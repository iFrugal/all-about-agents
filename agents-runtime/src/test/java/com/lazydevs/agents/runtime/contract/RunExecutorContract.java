package com.lazydevs.agents.runtime.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.runtime.run.RunExecutor;

/** What every {@link RunExecutor} must do: run the work, deliver cancellation to it, and forget finished runs. */
public abstract class RunExecutorContract {

    protected abstract RunExecutor newExecutor();

    @Test
    void cancellationReachesTheRunningWork() throws Exception {
        RunExecutor ex = newExecutor();
        CountDownLatch started = new CountDownLatch(1), done = new CountDownLatch(1);
        AtomicBoolean sawCancel = new AtomicBoolean();
        ex.submit("r1", c -> {
            started.countDown();
            long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (!c.cancelled() && System.nanoTime() < until) Thread.onSpinWait();
            sawCancel.set(c.cancelled());
            done.countDown();
        });
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(ex.isRunning("r1")).isTrue();
        assertThat(ex.cancel("r1")).isTrue();
        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(sawCancel).isTrue();
        long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (ex.isRunning("r1") && System.nanoTime() < until) Thread.sleep(10);
        assertThat(ex.isRunning("r1")).isFalse();
        assertThat(ex.cancel("r1")).isFalse();
    }

    @Test
    void unknownRunsCannotBeCancelled() {
        assertThat(newExecutor().cancel("nope")).isFalse();
    }
}
