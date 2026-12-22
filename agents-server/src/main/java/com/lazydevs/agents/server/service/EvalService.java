package com.lazydevs.agents.server.service;

import com.lazydevs.agents.eval.limit.LlmCallContext;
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

    public EvalService(ResultStore store, JudgeGateway judge, JudgeCache cache, ScorerRegistry scorers, List<TargetFactory> targetFactories,
                       ReviewService reviews, Metering metering) {
        this.store = store;
        this.judge = judge;
        this.cache = cache;
        this.scorers = scorers;
        this.targetFactories = List.copyOf(targetFactories);
        this.reviews = reviews;
        this.metering = metering;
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
        ExperimentResult r = execute(tenant, p, listener, List.of(), java.time.Instant.now());
        save(tenant, r);
        return r;
    }

    /** Runs the case trials not in {@code prior} and returns the whole result, unsaved. */
    public ExperimentResult execute(String tenant, Prepared p, Runner.Listener listener, List<com.lazydevs.agents.eval.model.CaseResult> prior,
                                    java.time.Instant started) {
        var cfg = p.loaded().config();
        metering.check(tenant, Math.max(0, p.dataset().cases().size() * cfg.trialsOrDefault() - prior.size()));
        var gateway = new CachingJudgeGateway(judge, cache);
        var runner = new Runner(scorers, new ScorerContext(gateway, cfg.judgeOrDefault()), SecretRedactor.global());
        var target = targets(tenant).create(cfg.target());
        var advisory = advisoryJudges(tenant, p);
        return ScopedValue.where(LlmCallContext.TENANT, tenant)
                .call(() -> runner.run(cfg, p.loaded().configHash(), p.dataset(), target, listener, advisory, prior, started));
    }

    /** Stores a finished run and meters it. */
    public void save(String tenant, ExperimentResult r) {
        store.save(tenant, r);
        metering.record(tenant, r);
    }

    /** LLM judges in this config that have not passed calibration; they report but do not gate. */
    public Set<String> advisoryJudges(String tenant, Prepared p) {
        var cfg = p.loaded().config();
        return reviews.advisoryJudges(tenant, cfg.scorers(), cfg.judgeOrDefault());
    }

    /** The judge with no cache in front of it, for rechecks that must see what the model answers today. */
    public JudgeGateway uncachedJudge() {
        return judge;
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
