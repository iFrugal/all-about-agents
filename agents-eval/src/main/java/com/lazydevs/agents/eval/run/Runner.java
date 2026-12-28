package com.lazydevs.agents.eval.run;

import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.eval.limit.RateLimitWait;
import java.security.SecureRandom;
import java.time.Duration;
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

import com.lazydevs.agents.eval.config.ExperimentConfig;
import com.lazydevs.agents.eval.config.ScorerSpec;
import com.lazydevs.agents.eval.dataset.Dataset;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.model.VersionStamp;
import com.lazydevs.agents.eval.scoring.CaseScorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import com.lazydevs.agents.eval.scoring.ScorerRegistry;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.eval.target.Target;
import com.lazydevs.agents.eval.target.TargetFailure;
import com.lazydevs.agents.eval.target.TargetResponse;

/**
 * Expands a dataset and trial count into jobs, runs them in parallel on virtual threads with a concurrency
 * limit, a per-call timeout and retries, then scores each trace. One failing case never stops a run. Time that a
 * target spends waiting for a rate limit does not count toward the timeout (that wait has its own bound), nor toward the
 * latency; the trace records it apart.
 */
public final class Runner {

    public static final String PLATFORM_VERSION = "all-about-agents/1.0.0";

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
        return run(cfg, configHash, dataset, target, listener, advisoryScorers, List.of(), Instant.now());
    }

    /**
     * Resumes a run. The case trials in {@code prior} that passed or failed are kept as they were and not run again. Those
     * that errored have no verdict, so they run again with the rest, and what their earlier attempts used is added to
     * their usage. {@code started} is when the run first started.
     *
     * <p>When {@code listener} throws, the run ends with that exception and starts no further cases.
     */
    public ExperimentResult run(ExperimentConfig cfg, String configHash, Dataset dataset, Target target,
                                Listener listener, java.util.Set<String> advisoryScorers, List<CaseResult> prior, Instant started) {
        List<CaseResult> kept = prior.stream().filter(r -> !r.errored()).toList();
        Set<String> doneKeys = new java.util.HashSet<>();
        kept.forEach(r -> doneKeys.add(r.caseId() + "#" + r.trial()));
        Map<String, Usage> usedBefore = new java.util.HashMap<>();
        prior.stream().filter(CaseResult::errored).forEach(r -> usedBefore.put(r.caseId() + "#" + r.trial(), r.trace().usage()));
        CaseScorer scorer = new CaseScorer(registry, cfg.scorers(), cfg.passThresholdOrDefault(), scorerContext, advisoryScorers);
        int trials = cfg.trialsOrDefault();
        int total = dataset.cases().size() * trials;
        Semaphore permits = new Semaphore(cfg.concurrencyOrDefault(), true);
        List<CaseResult> results = new ArrayList<>(kept);
        int timeout = cfg.target().timeoutOrDefault();
        int retries = cfg.target().retriesOrDefault();
        RateLimiter limiter = new RateLimiter(cfg.target().rateLimitPerSecond());
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            // Results are handed to the listener as each finishes, so a checkpoint never waits behind a slow case.
            java.util.concurrent.ExecutorCompletionService<CaseResult> completion = new java.util.concurrent.ExecutorCompletionService<>(pool);
            List<Future<CaseResult>> futures = new ArrayList<>();
            for (EvalCase c : dataset.cases()) {
                for (int trial = 1; trial <= trials; trial++) {
                    final int tr = trial;
                    if (doneKeys.contains(c.id() + "#" + trial)) continue;
                    Usage before = usedBefore.getOrDefault(c.id() + "#" + trial, Usage.ZERO);
                    // Model calls inside count against the caller's tenant LLM limits.
                    futures.add(completion.submit(LlmCallContext.propagate(() -> {
                        permits.acquire();
                        try {
                            limiter.acquire();
                            Trace trace = invoke(target, c, tr, timeout, retries, before, pool);
                            return scorer.score(c, trace);
                        } finally {
                            permits.release();
                        }
                    })));
                }
            }
            int done = results.size();
            for (int left = futures.size(); left > 0; left--) {
                CaseResult r;
                try {
                    r = completion.take().get();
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
        // Report in dataset order, then trial, whatever order they finished in.
        Map<String, Integer> order = new java.util.HashMap<>();
        for (EvalCase c : dataset.cases()) order.putIfAbsent(c.id(), order.size());
        results.sort(java.util.Comparator.<CaseResult>comparingInt(r -> order.getOrDefault(r.caseId(), Integer.MAX_VALUE)).thenComparingInt(CaseResult::trial));
        VersionStamp stamp = stamp(cfg, configHash, dataset, target, results);
        return new ExperimentResult(newId(), cfg.name(), started, Instant.now(), stamp, trials,
                cfg.passThresholdOrDefault(), cfg.experimentThresholdOrDefault(), results, Summaries.of(results));
    }

    private Trace invoke(Target target, EvalCase c, int trial, int timeoutSeconds, int retries, Usage before, ExecutorService pool) {
        String lastError = null;
        String status = Trace.ERROR;
        TargetFailure failed = null;
        Instant start = Instant.now();
        // Attempts that failed were paid for as well, also those from before a resume.
        Usage used = before;
        Duration waited = Duration.ZERO;
        for (int attempt = 0; attempt <= retries; attempt++) {
            start = Instant.now();
            failed = null;
            RateLimitWait waits = RateLimitWait.upTo(null);
            Future<TargetResponse> f = pool.submit(LlmCallContext.propagate(() -> waits.call(() -> target.invoke(c, trial))));
            try {
                TargetResponse r = get(f, timeoutSeconds, waits);
                return new Trace(Trace.SCHEMA_VERSION, c.id(), trial, target.version(), Trace.OK, null,
                        redactor.redact(r.output()),
                        r.toolCalls().stream().map(tc -> new com.lazydevs.agents.eval.model.ToolCall(tc.name(),
                                redactor.redact(tc.arguments()), redactor.redact(tc.result()), tc.decision(),
                                tc.error() == null ? null : redactor.redact(tc.error()))).toList(),
                        redactor.redact(r.endState()), r.model(), used.plus(r.usage()), start, Instant.now(),
                        r.spans().stream().map(this::redact).toList(),
                        r.securityEvents()).withWaited(waits.spent());
            } catch (TimeoutException e) {
                f.cancel(true);
                status = Trace.TIMEOUT;
                lastError = "no response within " + timeoutSeconds + " s";
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Trace.failure(c.id(), trial, target.version(), Trace.ERROR, "interrupted", start, used);
            } catch (ExecutionException e) {
                status = Trace.ERROR;
                failed = TargetFailure.of(e.getCause() == null ? e : e.getCause());
                used = used.plus(failed.usage());
                lastError = redactor.redact(failed.getMessage());
            }
            waited = waits.spent();
            if (waits.gaveUp()) break; // It waited as long as it may. Another attempt would only start that over.
            if (attempt < retries) {
                try {
                    Thread.sleep(200L * (attempt + 1));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (failed == null) return Trace.failure(c.id(), trial, target.version(), status, lastError, start, used).withWaited(waited);
        return new Trace(Trace.SCHEMA_VERSION, c.id(), trial, target.version(), status, lastError, null, List.of(), null, failed.model(),
                used, start, Instant.now(), failed.spans().stream().map(this::redact).toList(), List.of()).withWaited(waited);
    }

    /** The response, within the timeout plus the time the target spent waiting for rate limits. */
    private static TargetResponse get(Future<TargetResponse> f, int timeoutSeconds, RateLimitWait waits)
            throws InterruptedException, ExecutionException, TimeoutException {
        long started = System.nanoTime();
        while (true) {
            long left = TimeUnit.SECONDS.toNanos(timeoutSeconds) + waits.spent().toNanos() - (System.nanoTime() - started);
            if (left <= 0) throw new TimeoutException();
            try {
                return f.get(Math.max(left, 10_000_000), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                // It may have waited in the meantime: look again.
            }
        }
    }

    private Span redact(Span s) {
        return new Span(s.id(), s.parentId(), s.type(), s.name(), redactor.redact(s.input()), redactor.redact(s.output()),
                s.start(), s.end(), s.tokens(), s.cost(), s.error() == null ? null : redactor.redact(s.error()));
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
