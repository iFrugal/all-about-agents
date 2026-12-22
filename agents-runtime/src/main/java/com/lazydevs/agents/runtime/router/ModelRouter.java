package com.lazydevs.agents.runtime.router;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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
    private final Map<String, Breaker> breakers = new ConcurrentHashMap<>();

    public ModelRouter(Map<String, ModelClient> clients) {
        this(clients, Clock.systemUTC());
    }

    public ModelRouter(Map<String, ModelClient> clients, Clock clock) {
        this(Map.copyOf(clients)::get, clock);
    }

    /** @param clients resolves a model id to its client, or null when there is none */
    public ModelRouter(java.util.function.Function<String, ModelClient> clients, Clock clock) {
        this.clients = clients;
        this.clock = clock;
    }

    static final class Breaker {
        int failures;
        Instant openUntil = Instant.MIN;
    }

    public Routed route(RouteSpec spec, ModelRequest request, Set<String> tags, Validator validator) throws AllFailed {
        return route(spec, request, tags, validator, null);
    }

    /**
     * Routes and streams: each model's text goes to {@code sink} as it arrives. When a model fails after sending
     * text, the sink is told to restart before the next model in the route tries.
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
        for (String model : candidates) {
            ModelClient client = clients.apply(model);
            if (client == null) {
                attempts.add(new Attempt(model, "unknown", 0, "no client configured for " + model));
                continue;
            }
            Breaker b = breakers.computeIfAbsent(model, m -> new Breaker());
            synchronized (b) {
                if (clock.instant().isBefore(b.openUntil)) {
                    attempts.add(new Attempt(model, "circuit_open", 0, "skipped until " + b.openUntil));
                    continue;
                }
            }
            long start = System.nanoTime();
            boolean[] sent = {false};
            try {
                ModelReply reply = sink == null ? client.complete(request) : client.stream(request, t -> {
                    sent[0] = true;
                    sink.delta(t);
                });
                String problem = validator == null ? null : validator.problem(reply);
                if (problem != null) {
                    throw new ModelException(ModelException.Kind.INVALID_OUTPUT, problem);
                }
                synchronized (b) {
                    b.failures = 0;
                }
                attempts.add(new Attempt(model, "ok", ms(start), null));
                return new Routed(reply, model, ruleName, attempts);
            } catch (ModelException e) {
                attempts.add(new Attempt(model, e.kind().name().toLowerCase(), ms(start), e.getMessage()));
                if (sent[0]) sink.restart(model, e.kind().name().toLowerCase());
                if (e.kind() != ModelException.Kind.INVALID_OUTPUT) {
                    synchronized (b) {
                        if (++b.failures >= spec.breakerFailuresOrDefault()) {
                            b.openUntil = clock.instant().plusSeconds(spec.breakerCooldownOrDefault());
                            b.failures = 0;
                        }
                    }
                }
                if (!e.fallbackAllowed()) {
                    throw new AllFailed(model + " failed with " + e.kind() + " (not retried): " + e.getMessage(), attempts);
                }
            } catch (RuntimeException e) {
                attempts.add(new Attempt(model, "error", ms(start), String.valueOf(e.getMessage())));
                if (sent[0]) sink.restart(model, "error");
            }
        }
        throw new AllFailed("every model in the route failed", attempts);
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
