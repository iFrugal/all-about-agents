package dev.agentrel.core.run;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import dev.agentrel.core.config.ExperimentConfig;
import dev.agentrel.core.config.ScorerSpec;
import dev.agentrel.core.dataset.Dataset;
import dev.agentrel.core.json.Json;
import dev.agentrel.core.model.CaseResult;
import dev.agentrel.core.model.EvalCase;
import dev.agentrel.core.model.ExperimentResult;
import dev.agentrel.core.model.Trace;
import dev.agentrel.core.model.VersionStamp;
import dev.agentrel.core.scoring.CaseScorer;
import dev.agentrel.core.scoring.ScorerContext;
import dev.agentrel.core.scoring.ScorerRegistry;
import dev.agentrel.core.security.SecretRedactor;
import dev.agentrel.core.target.Target;
import dev.agentrel.core.target.TargetResponse;

/**
 * Expands a dataset and trial count into jobs, runs them in parallel on virtual threads with a concurrency
 * limit, a per-call timeout and retries, then scores each trace. One failing case never stops a run.
 */
public final class Runner {

    public static final String PLATFORM_VERSION = "aeval/0.1.0";

    public interface Listener {
        Listener NONE = (done, total, r) -> { };

        void onResult(int done, int total, CaseResult result);
    }

    private final ScorerRegistry registry;
    private final ScorerContext scorerContext;
    private final SecretRedactor redactor;

    public Runner(ScorerRegistry registry, ScorerContext scorerContext, SecretRedactor redactor) {
        this.registry = registry;
        this.scorerContext = scorerContext;
        this.redactor = redactor;
    }

    public ExperimentResult run(ExperimentConfig cfg, String configHash, Dataset dataset, Target target,
                                Listener listener) {
        return run(cfg, configHash, dataset, target, listener, java.util.Set.of());
    }

    public ExperimentResult run(ExperimentConfig cfg, String configHash, Dataset dataset, Target target,
                                Listener listener, java.util.Set<String> advisoryScorers) {
        Instant started = Instant.now();
        CaseScorer scorer = new CaseScorer(registry, cfg.scorers(), cfg.passThresholdOrDefault(), scorerContext, advisoryScorers);
        int trials = cfg.trialsOrDefault();
        int total = dataset.cases().size() * trials;
        Semaphore permits = new Semaphore(cfg.concurrencyOrDefault());
        List<CaseResult> results = new ArrayList<>();
        int timeout = cfg.target().timeoutOrDefault();
        int retries = cfg.target().retriesOrDefault();
        RateLimiter limiter = new RateLimiter(cfg.target().rateLimitPerSecond());
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<CaseResult>> futures = new ArrayList<>();
            for (EvalCase c : dataset.cases()) {
                for (int trial = 1; trial <= trials; trial++) {
                    final int tr = trial;
                    futures.add(pool.submit(() -> {
                        permits.acquire();
                        try {
                            limiter.acquire();
                            Trace trace = invoke(target, c, tr, timeout, retries, pool);
                            return scorer.score(c, trace);
                        } finally {
                            permits.release();
                        }
                    }));
                }
            }
            int done = 0;
            for (Future<CaseResult> f : futures) {
                CaseResult r;
                try {
                    r = f.get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("run interrupted", e);
                } catch (ExecutionException e) {
                    throw new IllegalStateException("scoring failed: " + e.getCause(), e.getCause());
                }
                results.add(r);
                listener.onResult(++done, total, r);
            }
        }
        VersionStamp stamp = stamp(cfg, configHash, dataset, target, results);
        return new ExperimentResult(newId(), cfg.name(), started, Instant.now(), stamp, trials,
                cfg.passThresholdOrDefault(), cfg.experimentThresholdOrDefault(), results, Summaries.of(results));
    }

    private Trace invoke(Target target, EvalCase c, int trial, int timeoutSeconds, int retries, ExecutorService pool) {
        String lastError = null;
        String status = Trace.ERROR;
        Instant start = Instant.now();
        for (int attempt = 0; attempt <= retries; attempt++) {
            start = Instant.now();
            Future<TargetResponse> f = pool.submit(() -> target.invoke(c, trial));
            try {
                TargetResponse r = f.get(timeoutSeconds, TimeUnit.SECONDS);
                return new Trace(Trace.SCHEMA_VERSION, c.id(), trial, target.version(), Trace.OK, null,
                        redactor.redact(r.output()),
                        r.toolCalls().stream().map(tc -> new dev.agentrel.core.model.ToolCall(tc.name(),
                                redactor.redact(tc.arguments()), redactor.redact(tc.result()), tc.decision(),
                                tc.error() == null ? null : redactor.redact(tc.error()))).toList(),
                        redactor.redact(r.endState()), r.model(), r.usage(), start, Instant.now(), r.spans(),
                        r.securityEvents());
            } catch (TimeoutException e) {
                f.cancel(true);
                status = Trace.TIMEOUT;
                lastError = "no response within " + timeoutSeconds + " s";
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Trace.failure(c.id(), trial, target.version(), Trace.ERROR, "interrupted", start);
            } catch (ExecutionException e) {
                status = Trace.ERROR;
                Throwable cause = e.getCause() == null ? e : e.getCause();
                lastError = redactor.redact(cause.getClass().getSimpleName() + ": " + cause.getMessage());
            }
            if (attempt < retries) {
                try {
                    Thread.sleep(200L * (attempt + 1));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return Trace.failure(c.id(), trial, target.version(), status, lastError, start);
    }

    private VersionStamp stamp(ExperimentConfig cfg, String configHash, Dataset ds, Target target, List<CaseResult> results) {
        Map<String, String> scorerVersions = new LinkedHashMap<>();
        for (ScorerSpec s : cfg.scorers()) {
            scorerVersions.put(s.effectiveName(), registry.get(s.type()).version() + "@" + Json.contentHash(
                    Json.object().put("w", s.effectiveWeight()).put("g", s.isGate()).set("c", s.config() == null ? Json.object() : s.config())));
        }
        String judgePrompt = cfg.scorers().stream().map(s -> registry.get(s.type()).judgePromptVersion())
                .filter(java.util.Objects::nonNull).distinct().sorted().reduce((a, b) -> a + "," + b).orElse(null);
        boolean usesJudge = judgePrompt != null;
        Set<String> observed = new TreeSet<>();
        for (CaseResult r : results) {
            if (r.trace().ok() && (r.trace().model().reported() != null || r.trace().model().requested() != null)) {
                observed.add(r.trace().model().identity());
            }
        }
        return new VersionStamp(PLATFORM_VERSION, ds.hash(), configHash, target.version(), scorerVersions,
                usesJudge ? cfg.judgeOrDefault().id() : null, judgePrompt,
                cfg.toolVersions(), observed);
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    static String newId() {
        byte[] b = new byte[3];
        RANDOM.nextBytes(b);
        return "exp_" + DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss").withZone(ZoneOffset.UTC).format(Instant.now())
                + "_" + HexFormat.of().formatHex(b);
    }
}
