package com.lazydevs.agents.eval.limit;

import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * How model calls wait when a model is rate limited, for a piece of work and everything inside it: the longest wait of
 * one model call, whether the work was stopped, and how long it has waited so far. It travels in a {@link ScopedValue}
 * like the tenant ({@link LlmCallContext#propagate} carries both to another thread).
 *
 * <p>Waits nest. Time spent waiting inside counts for every enclosing wait, so an eval can leave it out of the time it
 * gives a case, and stopping the outer work stops the waits inside.
 */
public final class RateLimitWait {

    static final ScopedValue<RateLimitWait> CURRENT = ScopedValue.newInstance();

    private final RateLimitWait parent;
    private final Duration max;
    private final BooleanSupplier stopped;
    private final LongSupplier nanos;
    private long spent;
    private long since;
    private int waiting;
    private boolean gaveUp;

    private RateLimitWait(RateLimitWait parent, Duration max, BooleanSupplier stopped, LongSupplier nanos) {
        this.parent = parent;
        this.max = max;
        this.stopped = stopped;
        this.nanos = nanos;
    }

    /** What applies to a call made here; without limits of its own when nothing was set. */
    public static RateLimitWait current() {
        return CURRENT.isBound() ? CURRENT.get() : new RateLimitWait(null, null, () -> false, System::nanoTime);
    }

    /** A wait inside the current one with another bound. Null keeps the bound. */
    public static RateLimitWait upTo(Duration max) {
        return current().within(max, System::nanoTime);
    }

    /** A wait inside this one. Null keeps the bound. @param nanos the clock to measure it with */
    public RateLimitWait within(Duration max, LongSupplier nanos) {
        return new RateLimitWait(this, max == null ? this.max : max, () -> false, nanos);
    }

    /** A wait inside the current one that also ends when {@code stopped} turns true. */
    public static RateLimitWait until(BooleanSupplier stopped) {
        RateLimitWait c = current();
        return new RateLimitWait(c, c.max, stopped, System::nanoTime);
    }

    /** Runs {@code op} with this wait applying to the model calls inside. */
    public <T, X extends Throwable> T call(ScopedValue.CallableOp<? extends T, X> op) throws X {
        return ScopedValue.where(CURRENT, this).call(op);
    }

    /** The longest that one model call may wait, or {@code otherwise} when none was set. */
    public Duration max(Duration otherwise) {
        return max == null ? otherwise : max;
    }

    /** Whether the work was stopped: do not wait any longer. */
    public boolean stopped() {
        return stopped.getAsBoolean() || Thread.currentThread().isInterrupted() || parent != null && parent.stopped();
    }

    /** Marks the start of a wait. Always followed by {@link #ended}. */
    public void started() {
        synchronized (this) {
            if (waiting++ == 0) since = nanos.getAsLong();
        }
        if (parent != null) parent.started();
    }

    public void ended() {
        synchronized (this) {
            if (--waiting == 0) spent += nanos.getAsLong() - since;
        }
        if (parent != null) parent.ended();
    }

    /** The time spent waiting so far, including a wait that is going on. */
    public synchronized Duration spent() {
        return Duration.ofNanos(spent + (waiting > 0 ? nanos.getAsLong() - since : 0));
    }

    /** A model call inside failed because its model stayed rate limited for longer than it may wait. */
    public void giveUp() {
        synchronized (this) {
            gaveUp = true;
        }
        if (parent != null) parent.giveUp();
    }

    /** Whether a model call inside gave up waiting, so doing the same work again at once would not help. */
    public synchronized boolean gaveUp() {
        return gaveUp;
    }
}
