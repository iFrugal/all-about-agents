package com.lazydevs.agents.server.online;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.LongAdder;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.MonitorStore;
import com.lazydevs.agents.api.store.MonitorStore.Monitor;
import com.lazydevs.agents.api.store.MonitorStore.OnlineScore;
import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.config.ScorerSpec;
import com.lazydevs.agents.eval.judge.CachingJudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeCache;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.eval.limit.RateLimitWait;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.privacy.PiiRedactor;
import com.lazydevs.agents.eval.scoring.CaseScorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import com.lazydevs.agents.eval.scoring.ScorerRegistry;
import com.lazydevs.agents.eval.security.LogText;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.providers.LlmLimitProperties;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Online evals: a sample of each agent's production calls is scored with the agent's monitor, after the caller has
 * its answer. Only scorers that need no expected answer can run (an LLM judge with a rubric, a JSON schema, a budget);
 * the command scorer never runs on live traffic. Sampling is by a hash of the trace id, so it is stable and unbiased.
 * Scoring runs on virtual threads with a cap on calls in flight; when the cap is reached a call is skipped, never queued
 * without bound, and the skip is counted.
 *
 * <p>A call that failed, such as one refused for rate limits, and a check that could not run say nothing about the
 * quality of an answer. They are kept as errors and left out of every rate and mean. The judge runs under the caller's
 * tenant and, like the judge of an eval, waits up to {@code agents.llm.limits.eval-max-wait} for a rate limit.
 */
@Service
public class OnlineEvals {

    private static final Logger log = LoggerFactory.getLogger(OnlineEvals.class);

    /** Scorers that may never run on live traffic, whatever the monitor says. */
    private static final java.util.Set<String> NEVER_ONLINE = java.util.Set.of("command");

    private static final int MAX_ERROR = 500;

    /**
     * {@code scored} calls have a verdict, and the rates and means are theirs. {@code errors} are the calls without one,
     * because the agent call failed or a check could not run; {@code errorsByScorer} counts the checks that could not.
     */
    public record Summary(int scored, int errors, Double passRate, Double meanScore, Map<String, Double> meanByScorer,
                          Map<String, Integer> errorsByScorer, long skippedWhenBusy) {}

    private final MonitorStore store;
    private final ScorerRegistry registry;
    private final JudgeGateway judge;
    private final JudgeCache cache;
    private final PlatformAudit audit;
    private final Semaphore inFlight;
    private final LlmLimitProperties limits;
    /** Per tenant and agent. */
    private final Map<String, LongAdder> skipped = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public OnlineEvals(MonitorStore store, ScorerRegistry registry, JudgeGateway judge, JudgeCache cache, PlatformAudit audit, LlmLimitProperties limits,
                       @Value("${agents.online.max-in-flight:16}") int maxInFlight) {
        this.store = store;
        this.registry = registry;
        this.judge = judge;
        this.cache = cache;
        this.audit = audit;
        this.limits = limits;
        this.inFlight = new Semaphore(Math.max(1, maxInFlight));
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }

    public Monitor put(String tenant, String actor, String agent, double rate, List<ScorerSpec> scorers, JudgeSpec judgeSpec,
                       Double passThreshold, boolean enabled) {
        if (rate < 0 || rate > 1) throw new IllegalArgumentException("rate must be between 0 and 1");
        if (scorers == null || scorers.isEmpty()) throw new IllegalArgumentException("add at least one scorer");
        if (passThreshold != null && (passThreshold < 0 || passThreshold > 1)) throw new IllegalArgumentException("passThreshold must be between 0 and 1");
        java.util.Set<String> names = new java.util.HashSet<>();
        for (ScorerSpec s : scorers) {
            if (s.type() == null || NEVER_ONLINE.contains(s.type())) throw new IllegalArgumentException("scorer type " + s.type() + " cannot run on live traffic");
            var scorer = registry.get(s.type());
            if (scorer.needsExpectation()) {
                throw new IllegalArgumentException("scorer " + s.effectiveName() + " needs an expected answer, which live traffic does not have");
            }
            if ("llm_judge".equals(s.type())) {
                if (s.config() == null || !s.config().path("rubric").isString()) {
                    throw new IllegalArgumentException("scorer " + s.effectiveName() + " needs a rubric in its config");
                }
                if (judgeSpec == null && !s.config().has("judge") && !s.config().path("judges").isArray()) {
                    throw new IllegalArgumentException("scorer " + s.effectiveName() + " needs a judge model: set the monitor's judge");
                }
            }
            if (!names.add(s.effectiveName())) throw new IllegalArgumentException("two scorers are named " + s.effectiveName());
        }
        var m = new Monitor(agent, rate, scorers, judgeSpec, passThreshold, enabled, actor, null);
        store.put(tenant, m);
        audit.record(tenant, actor, "agent.monitor", agent, Json.object().put("rate", rate).put("enabled", enabled));
        return store.find(tenant, agent).orElseThrow();
    }

    public Optional<Monitor> find(String tenant, String agent) {
        return store.find(tenant, agent);
    }

    public List<OnlineScore> recent(String tenant, String agent, int limit) {
        return store.recent(tenant, agent, limit);
    }

    public Summary summary(String tenant, String agent, int window) {
        return summary(tenant, agent, store.recent(tenant, agent, window));
    }

    /** A summary of these scores of one agent. */
    public Summary summary(String tenant, String agent, List<OnlineScore> rows) {
        List<OnlineScore> scored = rows.stream().filter(r -> !r.errored()).toList();
        long passed = scored.stream().filter(r -> CaseResult.PASS.equals(r.outcome())).count();
        var mean = scored.stream().mapToDouble(OnlineScore::score).average();
        Map<String, List<Double>> by = new java.util.TreeMap<>();
        Map<String, Integer> broken = new java.util.TreeMap<>();
        for (OnlineScore r : rows) {
            r.scores().properties().forEach(e -> {
                JsonNode v = e.getValue().get("value");
                String label = e.getValue().path("label").asString("");
                if (ScoreResult.ERROR.equals(label)) broken.merge(e.getKey(), 1, Integer::sum);
                else if (!ScoreResult.SKIPPED.equals(label) && v != null && v.isNumber()) by.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(v.asDouble());
            });
        }
        Map<String, Double> means = new java.util.TreeMap<>();
        by.forEach((k, v) -> means.put(k, v.stream().mapToDouble(Double::doubleValue).average().orElse(0)));
        LongAdder busy = skipped.get(key(tenant, agent));
        return new Summary(scored.size(), rows.size() - scored.size(), scored.isEmpty() ? null : (double) passed / scored.size(),
                mean.isPresent() ? mean.getAsDouble() : null, means, broken, busy == null ? 0 : busy.sum());
    }

    /**
     * Called after a production call is stored. Returns at once; the scoring, if the call is sampled, happens on
     * another thread. Never throws: a call that has its answer must not fail for its score.
     */
    public void observe(String tenant, String agent, String version, String traceId, JsonNode input, Trace trace) {
        if (traceId == null || trace == null) return;
        Monitor m;
        try {
            m = store.find(tenant, agent).orElse(null);
        } catch (RuntimeException e) {
            log.warn("online eval for {}: could not read its monitor: {}", LogText.line(agent), LogText.line(e.getMessage()));
            return;
        }
        if (m == null || !m.enabled() || !TraceStore.sampled(traceId, m.rate())) return;
        if (!inFlight.tryAcquire()) {
            skipped.computeIfAbsent(key(tenant, agent), k -> new LongAdder()).increment();
            return;
        }
        try {
            executor.submit(() -> {
                try {
                    score(tenant, m, version, traceId, input, trace);
                } catch (RuntimeException e) {
                    log.warn("online eval for {} failed: {}", LogText.line(agent), LogText.line(e.getMessage()));
                } finally {
                    inFlight.release();
                }
            });
        } catch (RejectedExecutionException stopping) {
            inFlight.release();
        }
    }

    private static String key(String tenant, String agent) {
        return tenant + "/" + agent;
    }

    private void score(String tenant, Monitor m, String version, String traceId, JsonNode input, Trace trace) {
        var ctx = new ScorerContext(new CachingJudgeGateway(judge, cache), m.judge());
        var scorer = new CaseScorer(registry, m.scorers(), m.passThreshold() == null ? 0.7 : m.passThreshold(), ctx);
        var c = new EvalCase(traceId, input == null ? Json.object() : input, Map.of(), List.of("online"));
        CaseResult r = ScopedValue.where(LlmCallContext.TENANT, tenant)
                .call(() -> RateLimitWait.upTo(limits.evalMaxWait()).call(() -> scorer.score(c, trace)));
        ObjectNode scores = Json.object();
        r.scores().forEach((name, s) -> scores.set(name, Json.MAPPER.valueToTree(s)));
        // A judge may quote what it read.
        JsonNode clean = PiiRedactor.all().redact(SecretRedactor.global().redact(scores));
        store.record(tenant, new OnlineScore(0, m.agent(), version, traceId, r.outcome(), r.weightedScore(), r.gateFailed(), clean, why(r), null));
    }

    /** Why there is no verdict, or null when there is one. */
    private static String why(CaseResult r) {
        if (!r.errored()) return null;
        String why = r.trace().ok() ? r.scores().entrySet().stream().filter(e -> e.getValue().errored()).map(e -> e.getKey() + ": " + e.getValue().reason())
                .collect(java.util.stream.Collectors.joining("; ")) : String.valueOf(r.trace().error());
        why = PiiRedactor.all().redact(SecretRedactor.global().redact(why));
        return why.length() <= MAX_ERROR ? why : why.substring(0, MAX_ERROR - 3) + "...";
    }
}
