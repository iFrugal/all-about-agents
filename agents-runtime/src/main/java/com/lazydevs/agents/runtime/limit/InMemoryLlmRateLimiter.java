package com.lazydevs.agents.runtime.limit;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import com.lazydevs.agents.runtime.model.ModelException;

/**
 * Token buckets in memory. Each limit refills continuously, so a limit of 600 requests a minute allows 10 a second
 * and bursts of up to 600. A call takes one request and its estimated tokens from every bucket that applies (its
 * model, its provider, its tenant), waits when one is short, and settles the real token count afterwards (a call
 * that used more than estimated leaves the bucket in debt, which slows the next calls).
 */
public final class InMemoryLlmRateLimiter implements LlmRateLimiter {

    /** How a refusal by this limiter starts, so it is not mistaken for a provider 429. */
    public static final String REFUSED = "rate limited before calling ";

    private final List<LimitRule> rules;
    private final LimitRule tenantRule;
    private final Duration maxWait;
    private final LongSupplier nanos;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final Map<String, Semaphore> inFlight = new ConcurrentHashMap<>();
    private final Map<String, Long> blockedUntil = new ConcurrentHashMap<>();

    private final int perProviderConcurrent;

    public InMemoryLlmRateLimiter(List<LimitRule> rules, LimitRule tenantRule, Duration maxWait) {
        this(rules, tenantRule, maxWait, 0);
    }

    /**
     * @param perProviderConcurrent a ceiling on calls in flight to each provider, on top of the rules (0 for none);
     *                              with virtual threads nothing else bounds how many calls run at once
     */
    public InMemoryLlmRateLimiter(List<LimitRule> rules, LimitRule tenantRule, Duration maxWait, int perProviderConcurrent) {
        this(rules, tenantRule, maxWait, System::nanoTime, perProviderConcurrent);
    }

    InMemoryLlmRateLimiter(List<LimitRule> rules, LimitRule tenantRule, Duration maxWait, LongSupplier nanos) {
        this(rules, tenantRule, maxWait, nanos, 0);
    }

    InMemoryLlmRateLimiter(List<LimitRule> rules, LimitRule tenantRule, Duration maxWait, LongSupplier nanos, int perProviderConcurrent) {
        this.perProviderConcurrent = Math.max(0, perProviderConcurrent);
        this.rules = rules == null ? List.of() : rules.stream().filter(r -> r.provider() != null && !r.isEmpty()).toList();
        this.tenantRule = tenantRule == null || tenantRule.isEmpty() ? null : tenantRule;
        this.maxWait = maxWait == null ? Duration.ofSeconds(10) : maxWait;
        this.nanos = nanos;
    }

    /** A limit that applies to a call, with the key its counts are kept under. */
    private record Scope(String key, LimitRule rule) {}

    private List<Scope> scopes(String modelId, String tenant) {
        int i = modelId == null ? -1 : modelId.indexOf(':');
        String provider = i > 0 ? modelId.substring(0, i) : modelId;
        String model = i > 0 ? modelId.substring(i + 1) : null;
        List<Scope> out = new ArrayList<>();
        for (LimitRule r : rules) {
            if (!r.provider().equals(provider)) continue;
            if (r.model() == null || r.model().isBlank()) out.add(new Scope("p:" + provider, r));
            else if (r.model().equals(model)) out.add(new Scope("m:" + provider + ":" + model, r));
        }
        if (perProviderConcurrent > 0) out.add(new Scope("c:" + provider, new LimitRule(provider, null, null, null, perProviderConcurrent)));
        if (tenantRule != null && tenant != null) out.add(new Scope("t:" + tenant, tenantRule));
        return out;
    }

    @Override
    public Permit acquire(String modelId, String tenant, long estimatedTokens) throws ModelException {
        List<Scope> scopes = scopes(modelId, tenant);
        long deadline = nanos.getAsLong() + maxWait.toNanos();
        Long blocked = blockedUntil.get(modelId);
        if (blocked != null && blocked - nanos.getAsLong() > 0) {
            if (blocked - deadline > 0) throw limited(modelId, "the provider asked to wait (429)");
            sleep(blocked - nanos.getAsLong());
        }
        if (scopes.isEmpty()) return NO_OP;

        // Calls in flight first, so a call that waits for a slot does not hold rate budget.
        List<Semaphore> held = new ArrayList<>();
        try {
            for (Scope s : scopes) {
                if (s.rule().concurrent() == 0) continue;
                Semaphore sem = inFlight.computeIfAbsent(s.key(), k -> new Semaphore(s.rule().concurrent(), true));
                long left = deadline - nanos.getAsLong();
                if (!sem.tryAcquire(Math.max(0, left), TimeUnit.NANOSECONDS)) {
                    throw limited(modelId, "too many calls in flight (" + describe(s) + ")");
                }
                held.add(sem);
            }
            List<Bucket> taken = take(modelId, scopes, estimatedTokens, deadline);
            return new Permit() {
                private boolean closed;

                @Override
                public void used(long tokens) {
                    for (Bucket b : taken) b.settle(tokens - estimatedTokens);
                }

                @Override
                public synchronized void close() {
                    if (closed) return;
                    closed = true;
                    held.forEach(Semaphore::release);
                }
            };
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            held.forEach(Semaphore::release);
            throw limited(modelId, "interrupted while waiting");
        } catch (ModelException | RuntimeException e) {
            held.forEach(Semaphore::release);
            throw e;
        }
    }

    private List<Bucket> take(String modelId, List<Scope> scopes, long tokens, long deadline) throws ModelException, InterruptedException {
        List<Bucket> applies = new ArrayList<>();
        for (Scope s : scopes) {
            if (s.rule().rpm() > 0) applies.add(buckets.computeIfAbsent(s.key() + "#rpm", k -> new Bucket(s.rule().rpm(), describe(s) + " requests/min")));
            if (s.rule().tpm() > 0) applies.add(buckets.computeIfAbsent(s.key() + "#tpm", k -> new Bucket(s.rule().tpm(), describe(s) + " tokens/min")));
        }
        while (true) {
            long now = nanos.getAsLong();
            long wait = 0;
            Bucket short_ = null;
            synchronized (this) {
                for (Bucket b : applies) {
                    long w = b.waitFor(b.isTokens() ? tokens : 1, now);
                    if (w > wait) {
                        wait = w;
                        short_ = b;
                    }
                }
                if (wait == 0) {
                    for (Bucket b : applies) b.take(b.isTokens() ? tokens : 1);
                    return applies.stream().filter(Bucket::isTokens).toList();
                }
            }
            if (now + wait - deadline > 0) throw limited(modelId, "over the limit of " + short_.label);
            sleep(wait);
        }
    }

    @Override
    public void backoff(String modelId, Duration retryAfter) {
        long until = nanos.getAsLong() + (retryAfter == null ? Duration.ofSeconds(5) : retryAfter).toNanos();
        blockedUntil.merge(modelId, until, Math::max);
    }

    private static String describe(Scope s) {
        return s.key().startsWith("t:") ? "tenant " + s.key().substring(2) : s.key().substring(2);
    }

    private static ModelException limited(String modelId, String why) {
        return new ModelException(ModelException.Kind.RATE_LIMITED, REFUSED + modelId + ": " + why + "; try again later");
    }

    private static void sleep(long nanos) throws ModelException {
        try {
            TimeUnit.NANOSECONDS.sleep(Math.max(0, nanos));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelException(ModelException.Kind.RATE_LIMITED, "interrupted while waiting for a rate limit");
        }
    }

    /** A token bucket refilling {@code perMinute} a minute. Guarded by the limiter's lock, except settle. */
    private final class Bucket {
        final double capacity;
        final double perNano;
        final String label;
        double level;
        long last;

        Bucket(long perMinute, String label) {
            this.capacity = perMinute;
            this.perNano = perMinute / 60e9;
            this.label = label;
            this.level = perMinute;
            this.last = nanos.getAsLong();
        }

        boolean isTokens() {
            return label.endsWith("tokens/min");
        }

        private void refill(long now) {
            level = Math.min(capacity, level + (now - last) * perNano);
            last = now;
        }

        /** Nanoseconds until {@code n} fit; a request larger than the bucket waits for a full bucket. */
        long waitFor(long n, long now) {
            refill(now);
            double need = Math.min(n, capacity) - level;
            return need <= 0 ? 0 : (long) Math.ceil(need / perNano);
        }

        void take(long n) {
            level -= Math.min(n, capacity);
        }

        void settle(long delta) {
            synchronized (InMemoryLlmRateLimiter.this) {
                refill(nanos.getAsLong());
                level = Math.min(capacity, level - delta);
            }
        }
    }
}
