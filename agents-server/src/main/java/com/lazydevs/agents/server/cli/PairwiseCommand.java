package com.lazydevs.agents.server.cli;

import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.judge.JudgeCache;
import com.lazydevs.agents.server.store.ResultStore;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.judge.CachingJudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.pairwise.PairwiseJudge;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "pairwise", description = "Pairwise judge: which of two runs answered each case better (order-swapped to cancel position bias).")
public class PairwiseCommand implements Callable<Integer> {
    @Parameters(index = "0") String a;
    @Parameters(index = "1") String b;
    @Option(names = "--rubric", required = true) String rubric;
    @Option(names = "--judge", defaultValue = "anthropic:claude-sonnet-5-5", description = "provider:model") String judgeId;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final ResultStore store;
    private final JudgeGateway judge;
    private final JudgeCache cache;

    public PairwiseCommand(ResultStore store, JudgeGateway judge, JudgeCache cache) {
        this.store = store;
        this.judge = judge;
        this.cache = cache;
    }

    @Override
    public Integer call() {
        String[] pm = judgeId.split(":", 2);
        var spec = new JudgeSpec(pm[0], pm.length > 1 ? pm[1] : pm[0], 0.0, 512);
        var r = new PairwiseJudge(new CachingJudgeGateway(judge, cache), spec)
                .compare(Common.load(store, tenant, a), Common.load(store, tenant, b), rubric);
        System.out.printf("%s wins %d, %s wins %d, ties %d; %s win rate %.1f%%%n", r.a(), r.aWins(), r.b(), r.bWins(), r.ties(), r.a(), r.aWinRate() * 100);
        r.cases().stream().filter(c -> !c.winner().equals("tie")).forEach(c -> System.out.printf("  %-28s %s%n", c.caseId(), c.winner()));
        return 0;
    }
}
