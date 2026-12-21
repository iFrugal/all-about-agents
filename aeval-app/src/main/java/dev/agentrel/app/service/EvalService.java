package dev.agentrel.app.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.springframework.stereotype.Service;

import dev.agentrel.app.store.JdbcJudgeCache;
import dev.agentrel.app.store.ResultStore;
import dev.agentrel.core.config.ConfigLoader;
import dev.agentrel.core.config.ScorerSpec;
import dev.agentrel.core.dataset.Dataset;
import dev.agentrel.core.dataset.DatasetLoader;
import dev.agentrel.core.judge.CachingJudgeGateway;
import dev.agentrel.core.judge.JudgeGateway;
import dev.agentrel.core.model.ExperimentResult;
import dev.agentrel.core.run.Runner;
import dev.agentrel.core.scoring.ScorerContext;
import dev.agentrel.core.scoring.ScorerRegistry;
import dev.agentrel.core.security.SecretRedactor;
import dev.agentrel.core.target.TargetRegistry;
import dev.agentrel.demo.RetailTarget;

/** Loads a config, runs it, stores the result. Shared by the CLI, the API and the scheduler. */
@Service
public class EvalService {

    private final ResultStore store;
    private final JudgeGateway judge;
    private final JdbcJudgeCache cache;
    private final ScorerRegistry scorers = ScorerRegistry.withBuiltins();
    private final TargetRegistry targets = new TargetRegistry().register("retail-sim", RetailTarget::new);

    public EvalService(ResultStore store, JudgeGateway judge, JdbcJudgeCache cache) {
        this.store = store;
        this.judge = judge;
        this.cache = cache;
    }

    public record Prepared(ConfigLoader.Loaded loaded, Dataset dataset) {}

    public Prepared prepare(Path configFile) throws IOException {
        ConfigLoader.Loaded loaded = new ConfigLoader().load(configFile);
        Dataset ds = new DatasetLoader().load(loaded.resolve(loaded.config().dataset()));
        return new Prepared(loaded, ds);
    }

    public ExperimentResult run(String tenant, Prepared p, Runner.Listener listener) {
        var cfg = p.loaded().config();
        var gateway = new CachingJudgeGateway(judge, cache);
        var runner = new Runner(scorers, new ScorerContext(gateway, cfg.judgeOrDefault()), SecretRedactor.global());
        ExperimentResult r = runner.run(cfg, p.loaded().configHash(), p.dataset(), targets.create(cfg.target()), listener);
        store.save(tenant, r);
        return r;
    }

    public List<String> injectionScorers(Prepared p) {
        return p.loaded().config().scorers().stream().filter(s -> "injection".equals(s.type()))
                .map(ScorerSpec::effectiveName).toList();
    }

    public ScorerRegistry scorers() {
        return scorers;
    }

    public TargetRegistry targets() {
        return targets;
    }
}
