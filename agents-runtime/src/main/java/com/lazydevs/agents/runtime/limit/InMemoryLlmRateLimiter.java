package com.lazydevs.agents.runtime.limit;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

import com.lazydevs.agents.eval.limit.RateLimitWait;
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

    /** How long a 429 without a Retry-After holds a model. A caller that keeps getting them waits longer by itself. */
    private static final Duration DEFAULT_HOLD = Duration.ofSeconds(1);
    /** A provider can ask for hours (a daily quota). Look again before that: the quota may have been raised. */
    private static final Duration LONGEST_HOLD = Duration.ofMinutes(5);
    private static final long STOP_CHECK_NANOS = 200_000_000;

    private final List<LimitRule> rules;
    private final LimitRule tenantRule;
    private final Duration maxWait;
    private final LongSupplier nanos;
    // Guarded by this.
    private final Map<String, Bucket> buckets = new HashMap<>();
    private final Map<String, Integer> inFlight = new HashMap<>();
    private final Map<String, Long> blockedUntil = new HashMap<>();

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
        return acquire(modelId, tenant, estimatedTokens, maxWait);
    }

    /**
     * Takes everything the call needs at once or, while anything is short, nothing: a call that waits for one limit
     * never holds a slot or budget that calls to other models, or of other tenants, could use.
     */
    @Override
    public Permit acquire(String modelId, String tenant, long estimatedTokens, Duration maxWait) throws ModelException {
        List<Scope> scopes = scopes(modelId, tenant);
        RateLimitWait work = RateLimitWait.current();
        synchronized (this) {
            List<Bucket> applies = buckets(scopes);
            long deadline = nanos.getAsLong() + maxWait.toNanos();
            while (true) {
                long now = nanos.getAsLong();
                Shortage s = shortage(modelId, scopes, applies, estimatedTokens, now);
                if (s == null) break;
                long left = deadline - now;
                if (left <= 0 || s.nanos() > left) throw limited(modelId, s);
                if (work.stopped()) throw limited(modelId, new Shortage("stopped while waiting", 0));
                try {
                    // Woken when a call ends. Otherwise looks again when there should be room, and now and then for a stop.
                    long nap = Math.min(Math.min(left, s.nanos() > 0 ? s.nanos() : left), STOP_CHECK_NANOS);
                    wait(nap / 1_000_000 + 1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            for (Bucket b : applies) b.take(b.isTokens() ? estimatedTokens : 1);
            List<String> held = scopes.stream().filter(s -> s.rule().concurrent() > 0).map(Scope::key).toList();
            held.forEach(k -> inFlight.merge(k, 1, Integer::sum));
            return permit(applies.stream().filter(Bucket::isTokens).toList(), held, estimatedTokens);
        }
    }

    private Permit permit(List<Bucket> taken, List<String> held, long estimatedTokens) {
        return new Permit() {
            private boolean closed;

            @Override
            public void used(long tokens) {
                for (Bucket b : taken) b.settle(tokens - estimatedTokens);
            }

            @Override
            public void close() {
                synchronized (InMemoryLlmRateLimiter.this) {
                    if (closed) return;
                    closed = true;
                    held.forEach(k -> inFlight.merge(k, -1, Integer::sum));
                    InMemoryLlmRateLimiter.this.notifyAll();
                }
            }
        };
    }

    private List<Bucket> buckets(List<Scope> scopes) {
        List<Bucket> out = new ArrayList<>();
        for (Scope s : scopes) {
            if (s.rule().rpm() > 0) out.add(buckets.computeIfAbsent(s.key() + "#rpm", k -> new Bucket(s.rule().rpm(), describe(s) + " requests/min")));
            if (s.rule().tpm() > 0) out.add(buckets.computeIfAbsent(s.key() + "#tpm", k -> new Bucket(s.rule().tpm(), describe(s) + " tokens/min")));
        }
        return out;
    }

    /** What a call cannot have yet, and for how long: 0 when that is not known, because it depends on other calls. */
    private record Shortage(String why, long nanos) {}

    /** The longest shortage, or null when the call can go now. */
    private Shortage shortage(String modelId, List<Scope> scopes, List<Bucket> applies, long tokens, long now) {
        long blocked = blockedUntil.getOrDefault(modelId, now) - now;
        Shortage longest = blocked > 0 ? new Shortage("the provider asked to wait (429)", blocked) : null;
        for (Bucket b : applies) {
            long w = b.waitFor(b.isTokens() ? tokens : 1, now);
            if (w > 0 && (longest == null || w > longest.nanos())) longest = new Shortage("over the limit of " + b.label, w);
        }
        if (longest != null) return longest;
        for (Scope s : scopes) {
            if (s.rule().concurrent() > 0 && inFlight.getOrDefault(s.key(), 0) >= s.rule().concurrent()) {
                return new Shortage("too many calls in flight (" + describe(s) + ")", 0);
            }
        }
        return null;
    }

    @Override
    public void backoff(String modelId, Duration retryAfter) {
        Duration hold = retryAfter == null ? DEFAULT_HOLD : retryAfter.compareTo(LONGEST_HOLD) > 0 ? LONGEST_HOLD : retryAfter;
        synchronized (this) {
            blockedUntil.merge(modelId, nanos.getAsLong() + hold.toNanos(), Math::max);
        }
    }

    private static String describe(Scope s) {
        return s.key().startsWith("t:") ? "tenant " + s.key().substring(2) : s.key().substring(2);
    }

    private static ModelException limited(String modelId, Shortage s) {
        return new ModelException(ModelException.Kind.RATE_LIMITED, REFUSED + modelId + ": " + s.why() + "; try again later",
                s.nanos() > 0 ? Duration.ofNanos(s.nanos()) : null);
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
