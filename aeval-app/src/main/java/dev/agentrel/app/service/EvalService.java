package dev.agentrel.app.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;

import dev.agentrel.app.review.ReviewService;
import dev.agentrel.app.store.ResultStore;
import dev.agentrel.core.config.ConfigLoader;
import dev.agentrel.core.config.ScorerSpec;
import dev.agentrel.core.dataset.Dataset;
import dev.agentrel.core.dataset.DatasetLoader;
import dev.agentrel.app.platform.Metering;
import dev.agentrel.core.judge.CachingJudgeGateway;
import dev.agentrel.core.judge.JudgeCache;
import dev.agentrel.core.target.TargetFactory;
import dev.agentrel.core.judge.JudgeGateway;
import dev.agentrel.core.model.ExperimentResult;
import dev.agentrel.core.run.Runner;
import dev.agentrel.core.scoring.ScorerContext;
import dev.agentrel.core.scoring.ScorerRegistry;
import dev.agentrel.core.security.SecretRedactor;
import dev.agentrel.core.target.TargetRegistry;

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

    public Prepared prepare(Path configFile) throws IOException {
        ConfigLoader.Loaded loaded = new ConfigLoader().load(configFile);
        Dataset ds = new DatasetLoader().load(loaded.resolve(loaded.config().dataset()));
        return new Prepared(loaded, ds);
    }

    public ExperimentResult run(String tenant, Prepared p, Runner.Listener listener) {
        var cfg = p.loaded().config();
        metering.check(tenant, p.dataset().cases().size() * cfg.trialsOrDefault());
        var gateway = new CachingJudgeGateway(judge, cache);
        var runner = new Runner(scorers, new ScorerContext(gateway, cfg.judgeOrDefault()), SecretRedactor.global());
        ExperimentResult r = runner.run(cfg, p.loaded().configHash(), p.dataset(), targets(tenant).create(cfg.target()), listener,
                advisoryJudges(tenant, p));
        store.save(tenant, r);
        metering.record(tenant, r);
        return r;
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
