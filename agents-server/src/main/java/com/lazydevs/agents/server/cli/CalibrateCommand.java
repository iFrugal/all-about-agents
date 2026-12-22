package com.lazydevs.agents.server.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.review.ReviewService;
import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.store.ResultStore;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Component
@Command(name = "calibrate", description = {
        "Measure an LLM judge's agreement with human labels (Cohen's kappa).",
        "A judge below the threshold, or never measured, runs as advisory: it reports but does not gate.",
        "--recheck scores the labeled items again with no cache, to catch a judge model that changed."})
public class CalibrateCommand implements Callable<Integer> {
    @Option(names = {"-c", "--config"}, required = true) Path config;
    @Option(names = "--scorer", required = true, description = "Name of the llm_judge scorer in the config") String scorer;
    @Option(names = "--recheck") boolean recheck;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final ReviewService reviews;
    private final EvalService eval;

    public CalibrateCommand(ReviewService reviews, EvalService eval) {
        this.reviews = reviews;
        this.eval = eval;
    }

    @Override
    public Integer call() throws Exception {
        var p = eval.prepare(config);
        var cfg = p.loaded().config();
        var spec = cfg.scorers().stream().filter(s -> s.effectiveName().equals(scorer)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no scorer named " + scorer));
        String key = ReviewService.judgeKey(spec, cfg.judgeOrDefault());
        var prev = reviews.latest(tenant, key);
        var c = recheck ? reviews.recheck(tenant, ReviewCommand.actor(), p, scorer, eval.uncachedJudge())
                : reviews.calibrate(tenant, ReviewCommand.actor(), key);
        System.out.println("judge: " + key);
        System.out.printf("labeled items: %d, accuracy %.1f%%, kappa %.3f%n", c.n(), c.accuracy() * 100, c.kappa());
        prev.ifPresent(x -> System.out.printf("previous kappa: %.3f (%s)%n", x.kappa(), x.kind()));
        System.out.println(c.canGate() ? "CALIBRATED: this judge may gate releases."
                : "NOT CALIBRATED: this judge runs as advisory (needs enough labels and kappa at or above the threshold).");
        return c.canGate() ? 0 : 3;
    }
}
