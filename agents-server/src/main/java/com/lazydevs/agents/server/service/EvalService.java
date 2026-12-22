package com.lazydevs.agents.server.service;

import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.eval.limit.RateLimitWait;
import com.lazydevs.agents.providers.LlmLimitProperties;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.lazydevs.agents.server.review.ReviewService;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.eval.config.ConfigLoader;
import com.lazydevs.agents.eval.config.ScorerSpec;
import com.lazydevs.agents.eval.dataset.Dataset;
import com.lazydevs.agents.eval.dataset.DatasetLoader;
import com.lazydevs.agents.server.platform.Metering;
import com.lazydevs.agents.eval.judge.CachingJudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeCache;
import com.lazydevs.agents.eval.target.TargetFactory;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.run.Runner;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import com.lazydevs.agents.eval.scoring.ScorerRegistry;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.eval.target.TargetRegistry;

/** Loads a config, runs it, stores the result. Shared by the CLI, the API and the scheduler. */
@Service
public class EvalService {

    private final ResultStore store;
    private final JudgeGateway judge;
    private final JudgeCache cache;
    private final ScorerRegistry scorers;
    private final List<TargetFactory> targetFactories;
    private final ReviewService reviews;
    private final Metering metering;
    private final LlmLimitProperties limits;

    public EvalService(ResultStore store, JudgeGateway judge, JudgeCache cache, ScorerRegistry scorers, List<TargetFactory> targetFactories,
                       ReviewService reviews, Metering metering, LlmLimitProperties limits) {
        this.store = store;
        this.judge = judge;
        this.cache = cache;
        this.scorers = scorers;
        this.targetFactories = List.copyOf(targetFactories);
        this.reviews = reviews;
        this.metering = metering;
        this.limits = limits;
    }

    public record Prepared(ConfigLoader.Loaded loaded, Dataset dataset) {}

    /** For day-to-day runs: the dataset without its holdout cases. */
    public Prepared prepare(Path configFile) throws IOException {
        Prepared all = prepareForGate(configFile);
        return new Prepared(all.loaded(), all.dataset().withoutHoldout());
    }

    /** For the release gate: every case, the holdout set included. */
    public Prepared prepareForGate(Path configFile) throws IOException {
        ConfigLoader.Loaded loaded = new ConfigLoader().load(configFile);
        Dataset ds = new DatasetLoader().load(loaded.resolve(loaded.config().dataset()));
        return new Prepared(loaded, ds);
    }

    public ExperimentResult run(String tenant, Prepared p, Runner.Listener listener) {
        Executed e = execute(tenant, p, listener, List.of(), java.time.Instant.now());
        save(tenant, e);
        return e.result();
    }

    /** A run that finished. {@code tokensCounted} says that its tokens are in the usage already, see {@link Metering#record}. */
    public record Executed(ExperimentResult result, boolean tokensCounted) {}

    /** Runs the case trials without a verdict in {@code prior} (see {@link Runner}) and returns the whole result, unsaved. */
    public Executed execute(String tenant, Prepared p, Runner.Listener listener, List<com.lazydevs.agents.eval.model.CaseResult> prior,
                                    java.time.Instant started) {
        var cfg = p.loaded().config();
        int kept = (int) prior.stream().filter(r -> !r.errored()).count();
        metering.check(tenant, Math.max(0, p.dataset().cases().size() * cfg.trialsOrDefault() - kept));
        var gateway = new CachingJudgeGateway(judge, cache);
        var runner = new Runner(scorers, new ScorerContext(gateway, cfg.judgeOrDefault()), SecretRedactor.global());
        var target = targets(tenant).create(cfg.target());
        var advisory = advisoryJudges(tenant, p);
        // A slow eval that finishes is worth more than a fast one with errors, so its calls wait longer for rate limits.
        ExperimentResult r = ScopedValue.where(LlmCallContext.TENANT, tenant).call(() -> RateLimitWait.upTo(limits.evalMaxWait())
                .call(() -> runner.run(cfg, p.loaded().configHash(), p.dataset(), target, listener, advisory, prior, started)));
        return new Executed(r, target.usageCounted());
    }

    /** Stores a finished run and counts it in the usage of the tenant. */
    public void save(String tenant, Executed e) {
        store(tenant, e);
        meter(tenant, e);
    }

    void store(String tenant, Executed e) {
        store.save(tenant, e.result());
    }

    /** Counts a finished run once, as a whole: the case trials that it kept from before a resume have not been counted yet. */
    void meter(String tenant, Executed e) {
        metering.record(tenant, e.result(), e.tokensCounted());
    }

    /** LLM judges in this config that have not passed calibration; they report but do not gate. */
    public Set<String> advisoryJudges(String tenant, Prepared p) {
        var cfg = p.loaded().config();
        return reviews.advisoryJudges(tenant, cfg.scorers(), cfg.judgeOrDefault());
    }

    /** The judge with no cache in front of it, for rechecks that must see what the model answers today. */
    public JudgeGateway uncachedJudge() {
        return r -> RateLimitWait.upTo(limits.evalMaxWait()).call(() -> judge.complete(r));
    }

    public List<String> injectionScorers(Prepared p) {
        return p.loaded().config().scorers().stream().filter(s -> "injection".equals(s.type()))
                .map(ScorerSpec::effectiveName).toList();
    }

    public ScorerRegistry scorers() {
        return scorers;
    }

    /**
     * Targets are built per tenant, so an imported-trace target only ever sees its own tenant's traces. Types come
     * from TargetFactory beans and ServiceLoader (the demo's "retail-sim" when its jar is present).
     */
    public TargetRegistry targets(String tenant) {
        return new TargetRegistry(tenant, targetFactories);
    }

}
