package com.lazydevs.agents.runtime.router;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;

import com.lazydevs.agents.eval.limit.RateLimitWait;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.runtime.model.DeltaSink;
import com.lazydevs.agents.runtime.model.ModelClient;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ModelRequest;

/**
 * Picks the candidate models for a call from the route, then tries them in order with fallback and per-model
 * circuit breakers. Every attempt is recorded so traces show which model answered and why others did not.
 * Non-retryable failures (bad request, auth, content filter) stop at once: another model would not help, and
 * retrying a filtered request elsewhere could route around a safety decision.
 *
 * <p>A rate-limited model is busy, not broken: that never opens its breaker. The next model is tried at once. When none
 * can answer, the router waits for the provider's Retry-After, or for a time that doubles, and asks the rate-limited
 * models again. All waits of one call together stay within the bound of {@link RateLimitWait}, or the router's own.
 */
public final class ModelRouter {

    public record Attempt(String model, String outcome, long latencyMs, String error) {}

    public record Routed(ModelReply reply, String model, String rule, List<Attempt> attempts) {}

    public static final class AllFailed extends Exception {
        private final List<Attempt> attempts;

        AllFailed(String message, List<Attempt> attempts) {
            super(message);
            this.attempts = List.copyOf(attempts);
        }

        public List<Attempt> attempts() {
            return attempts;
        }
    }

    /** Validates a reply; returning a message rejects it and moves on as INVALID_OUTPUT. */
    public interface Validator {
        String problem(ModelReply reply);
    }

    private final java.util.function.Function<String, ModelClient> clients;
    private final Clock clock;
    private final Duration maxWait;
    private final LongSupplier nanos;
    private final Sleeper sleeper;
    private final Map<String, Breaker> breakers = new ConcurrentHashMap<>();

    public ModelRouter(Map<String, ModelClient> clients) {
        this(clients, Clock.systemUTC());
    }

    public ModelRouter(Map<String, ModelClient> clients, Clock clock) {
        this(Map.copyOf(clients)::get, clock);
    }

    /** @param clients resolves a model id to its client, or null when there is none */
    public ModelRouter(java.util.function.Function<String, ModelClient> clients, Clock clock) {
        this(clients, clock, DEFAULT_MAX_WAIT);
    }

    /** @param maxWait how long one call may wait for rate limits in total, unless a {@link RateLimitWait} says otherwise */
    public ModelRouter(java.util.function.Function<String, ModelClient> clients, Clock clock, Duration maxWait) {
        this(clients, clock, maxWait, System::nanoTime, Thread::sleep);
    }

    ModelRouter(java.util.function.Function<String, ModelClient> clients, Clock clock, Duration maxWait, LongSupplier nanos, Sleeper sleeper) {
        this.clients = clients;
        this.clock = clock;
        this.maxWait = maxWait;
        this.nanos = nanos;
        this.sleeper = sleeper;
    }

    interface Sleeper {
        void sleep(Duration d) throws InterruptedException;
    }

    private static final Duration DEFAULT_MAX_WAIT = Duration.ofSeconds(10);
    private static final Duration LONGEST_PAUSE = Duration.ofSeconds(30);
    /** How often a wait looks whether the work was stopped. */
    private static final Duration STOP_CHECK = Duration.ofMillis(200);

    static final class Breaker {
        int failures;
        String last;
        Instant openUntil = Instant.MIN;
    }

    public Routed route(RouteSpec spec, ModelRequest request, Set<String> tags, Validator validator) throws AllFailed {
        return route(spec, request, tags, validator, null);
    }

    /**
     * Routes and streams: each model's text goes to {@code sink} as it arrives. When a model fails after sending
     * text, the sink is told to restart before the next attempt, on another model or again on the same one.
     */
    public Routed route(RouteSpec spec, ModelRequest request, Set<String> tags, Validator validator, DeltaSink sink) throws AllFailed {
        String ruleName = "fallback";
        List<String> candidates = spec.fallback();
        for (RouteSpec.Rule r : spec.rules()) {
            if (tags.containsAll(r.tags()) && (r.maxInputChars() == null || request.inputChars() <= r.maxInputChars())) {
                ruleName = r.name() == null ? "rule" : r.name();
                candidates = new ArrayList<>(r.use());
                spec.fallback().stream().filter(m -> !r.use().contains(m)).forEach(candidates::add);
                break;
            }
        }
        if (candidates.isEmpty()) {
            throw new AllFailed("the route has no models", List.of());
        }
        List<Attempt> attempts = new ArrayList<>();
        RateLimitWait current = RateLimitWait.current();
        RateLimitWait wait = current.within(current.max(maxWait), nanos);
        for (int round = 1; ; round++) {
            Map<String, ModelException> limited = new LinkedHashMap<>();
            // With another model to go to there is no waiting for room; the only one left may as well queue for it.
            boolean alone = candidates.stream().filter(this::usable).count() < 2;
            for (String model : candidates) {
                ModelReply reply = attempt(spec, model, request, validator, sink, attempts, limited, wait, alone ? left(wait) : Duration.ZERO);
                if (reply != null) return new Routed(reply, model, ruleName, attempts);
            }
            if (limited.isEmpty()) {
                throw new AllFailed("every model in the route failed: " + reasons(attempts, Set.of()), attempts);
            }
            pause(round, limited, wait, attempts);
            candidates = List.copyOf(limited.keySet());
        }
    }

    /** The reply of one model, or null when the next one may be tried. @param forRoom how long it may wait for the platform's own limits */
    private ModelReply attempt(RouteSpec spec, String model, ModelRequest request, Validator validator, DeltaSink sink, List<Attempt> attempts,
                               Map<String, ModelException> limited, RateLimitWait wait, Duration forRoom) throws AllFailed {
        ModelClient client = clients.apply(model);
        if (client == null) {
            attempts.add(new Attempt(model, "unknown", 0, "no client configured for " + model));
            return null;
        }
        Breaker b = breakers.computeIfAbsent(model, m -> new Breaker());
        synchronized (b) {
            if (clock.instant().isBefore(b.openUntil)) {
                attempts.add(new Attempt(model, "circuit_open", 0, "skipped until " + b.openUntil + " after repeated failures, the last one: " + b.last));
                return null;
            }
        }
        var call = new Call(model, System.nanoTime(), wait, wait.spent(), attempts);
        boolean[] sent = {false};
        boolean[] sinkFailed = {false};
        DeltaSink out = sink == null ? null : t -> {
            sent[0] = true;
            try {
                sink.delta(t);
            } catch (RuntimeException e) {
                sinkFailed[0] = true;
                throw e;
            }
        };
        try {
            ModelReply reply = wait.within(forRoom, nanos).call(() -> out == null ? client.complete(request) : client.stream(request, out));
            String problem = validator == null ? null : validator.problem(reply);
            if (problem != null) {
                throw new ModelException(ModelException.Kind.INVALID_OUTPUT, problem);
            }
            synchronized (b) {
                b.failures = 0;
            }
            call.ended("ok", null);
            return reply;
        } catch (ModelException e) {
            String outcome = outcome(e);
            call.ended(outcome, e.getMessage());
            if (sent[0]) sink.restart(model, outcome);
            switch (e.kind()) {
                case RATE_LIMITED -> limited.put(model, e);
                case TIMEOUT, UNAVAILABLE, AUTH -> failed(b, spec, outcome);
                // The request or the answer was at fault, which says nothing about the next call.
                case INVALID_OUTPUT, BAD_REQUEST, CONTENT_FILTERED, BUDGET -> { }
            }
            if (!e.fallbackAllowed()) {
                throw new AllFailed(model + " failed with " + e.kind() + " (not retried): " + e.getMessage(), attempts);
            }
        } catch (RuntimeException e) {
            call.ended("error", String.valueOf(e.getMessage()));
            if (sent[0]) sink.restart(model, "error");
            if (!sinkFailed[0]) failed(b, spec, "error");
        }
        return null;
    }

    /** One call to a client, which may have waited for the platform's own limits before it reached the model. */
    private record Call(String model, long start, RateLimitWait waits, Duration waitedBefore, List<Attempt> attempts) {
        void ended(String outcome, String error) {
            Duration waited = waits.spent().minus(waitedBefore);
            if (waited.toMillis() >= 100) {
                attempts.add(new Attempt(model, "rate_limited", waited.toMillis(), "waited " + seconds(waited) + " for room under the limits before calling"));
            }
            attempts.add(new Attempt(model, outcome, Math.max(0, (System.nanoTime() - start) / 1_000_000 - waited.toMillis()), error));
        }
    }

    private void failed(Breaker b, RouteSpec spec, String outcome) {
        synchronized (b) {
            b.last = outcome;
            if (++b.failures >= spec.breakerFailuresOrDefault()) {
                b.openUntil = clock.instant().plusSeconds(spec.breakerCooldownOrDefault());
                b.failures = 0;
            }
        }
    }

    private boolean usable(String model) {
        if (clients.apply(model) == null) return false;
        Breaker b = breakers.get(model);
        if (b == null) return true;
        synchronized (b) {
            return !clock.instant().isBefore(b.openUntil);
        }
    }

    /** Waits until the first of the rate-limited models may have room again. Fails when that takes too long, or the work was stopped. */
    private void pause(int round, Map<String, ModelException> limited, RateLimitWait wait, List<Attempt> attempts) throws AllFailed {
        Duration left = left(wait);
        Duration growing = min(Duration.ofSeconds(1L << Math.min(round - 1, 5)), LONGEST_PAUSE);
        Duration pause = null;
        for (ModelException e : limited.values()) {
            // A provider that keeps saying "one second" is asked less and less often too, but it is never asked early.
            Duration d = min(growing, left);
            if (e.retryAfter() != null && e.retryAfter().compareTo(d) > 0) d = e.retryAfter();
            pause = pause == null ? d : min(pause, d);
        }
        if (wait.stopped()) throw new AllFailed("stopped while " + String.join(", ", limited.keySet()) + " was rate limited", attempts);
        if (left.isZero() || pause.compareTo(left) > 0) {
            wait.giveUp();
            String waited = wait.spent().compareTo(Duration.ofMillis(500)) < 0 ? "" : " after waiting " + seconds(wait.spent());
            String asked = left.isZero() ? "" : " (it needs " + seconds(pause) + " more, over the limit of " + seconds(wait.max(maxWait)) + ")";
            throw new AllFailed("rate limited by " + String.join(", ", limited.keySet()) + waited + asked + ": " + reasons(attempts, limited.keySet()), attempts);
        }
        // Spread out, so that calls refused together do not come back together.
        pause = min(pause.plusMillis(ThreadLocalRandom.current().nextLong(1 + Math.min(1000, pause.toMillis() / 5))), left);
        wait.started();
        try {
            for (Duration rest = pause; rest.isPositive() && !wait.stopped(); rest = rest.minus(STOP_CHECK)) sleeper.sleep(min(rest, STOP_CHECK));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            wait.ended();
        }
        if (wait.stopped()) throw new AllFailed("stopped while " + String.join(", ", limited.keySet()) + " was rate limited", attempts);
        int last = attempts.size() - 1;
        while (!"rate_limited".equals(attempts.get(last).outcome())) last--;
        Attempt a = attempts.get(last);
        attempts.set(last, new Attempt(a.model(), a.outcome(), a.latencyMs(), a.error() + "; waited " + seconds(pause) + " before the next try"));
    }

    private Duration left(RateLimitWait wait) {
        Duration left = wait.max(maxWait).minus(wait.spent());
        return left.isNegative() ? Duration.ZERO : left;
    }

    private static Duration min(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    /** The last failure of each model: its message, with the outcome in front unless the caller has named it ({@code known}). */
    private static String reasons(List<Attempt> attempts, Set<String> known) {
        Map<String, String> last = new LinkedHashMap<>();
        for (Attempt a : attempts) {
            String why = String.valueOf(a.error()).replaceFirst("; waited [0-9.]+ m?s before the next try$", "");
            why = SecretRedactor.global().redact(why);
            if (why.length() > 300) why = why.substring(0, 300) + "...";
            last.put(a.model(), known.contains(a.model()) ? why : a.model() + ": " + a.outcome() + ": " + why);
        }
        return String.join("; ", last.values());
    }

    private static String outcome(ModelException e) {
        return e.kind().name().toLowerCase(java.util.Locale.ROOT);
    }

    private static String seconds(Duration d) {
        return d.toMillis() < 950 ? d.toMillis() + " ms" : Math.round(d.toMillis() / 1000.0) + " s";
    }
}
