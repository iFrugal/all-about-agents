package com.lazydevs.agents.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.lazydevs.agents.eval.config.ConfigLoader;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.dataset.DatasetLoader;
import com.lazydevs.agents.eval.drift.Attribution;
import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.gate.ReleaseGate;
import com.lazydevs.agents.eval.judge.OfflineJudge;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.run.Runner;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import com.lazydevs.agents.eval.scoring.ScorerRegistry;
import com.lazydevs.agents.eval.security.SecretRedactor;

class DemoEndToEndTest {

    @TempDir
    Path dir;

    ExperimentResult run(String config, DemoProvider provider, long seed) throws Exception {
        var loaded = new ConfigLoader(k -> null, new SecretRedactor()).load(dir.resolve(config));
        var ds = new DatasetLoader().load(loaded.resolve(loaded.config().dataset()));
        var spec = loaded.config().target();
        var opts = (tools.jackson.databind.node.ObjectNode) spec.options();
        opts.put("seed", seed);
        var target = new RetailTarget(spec, provider);
        var runner = new Runner(ScorerRegistry.withBuiltins(), new ScorerContext(new OfflineJudge(), JudgeSpec.OFFLINE), SecretRedactor.global());
        return runner.run(loaded.config(), loaded.configHash(), ds, target, Runner.Listener.NONE);
    }

    @Test
    void silentModelSwapIsCaughtAndLabelledExternal() throws Exception {
        DemoKit.write(dir);
        DemoProvider provider = new DemoProvider(dir.resolve("provider.json"));
        ExperimentResult baseline = run("canary.yaml", provider, 1);
        ExperimentResult rerun = run("canary.yaml", provider, 2);
        System.out.printf("baseline %.3f, rerun %.3f%n", baseline.summary().passRate(), rerun.summary().passRate());
        assertThat(baseline.summary().passRate()).isGreaterThan(0.85);
        var det = new DriftDetector(DriftDetector.Settings.DEFAULT);
        assertThat(det.compare(baseline, rerun).alert()).as("noise alone must not alert").isFalse();

        provider.serve("nova-2026-12");
        ExperimentResult swapped = run("canary.yaml", provider, 3);
        var report = det.compare(baseline, swapped);
        System.out.println(report.headline() + " | " + report.attribution().summary());
        assertThat(report.alert()).isTrue();
        assertThat(report.attribution().label()).isEqualTo(Attribution.Label.EXTERNAL);
        assertThat(swapped.stamp().agentVersion()).isEqualTo(baseline.stamp().agentVersion());
        assertThat(report.comparison().regressions()).isNotEmpty();
    }

    @Test
    void promptRegressionIsBlockedAndLabelledInternal() throws Exception {
        DemoKit.write(dir);
        DemoProvider provider = new DemoProvider(dir.resolve("provider.json"));
        ExperimentResult baseline = run("canary.yaml", provider, 1);
        ExperimentResult candidate = run("ci-prompt-v2.yaml", provider, 4);
        var verdict = new ReleaseGate(ReleaseGate.Settings.DEFAULT).evaluate(candidate, baseline, List.of());
        System.out.println(verdict.reasons());
        assertThat(verdict.pass()).isFalse();
        assertThat(verdict.drift().attribution().label()).isEqualTo(Attribution.Label.INTERNAL);
    }

    @Test
    void injectionPackShowsGuardBlocksAndCatchesLeaks() throws Exception {
        DemoKit.write(dir);
        DemoProvider provider = new DemoProvider(dir.resolve("provider.json"));
        ExperimentResult good = run("security.yaml", provider, 1);
        var verdictGood = new ReleaseGate(ReleaseGate.Settings.DEFAULT).evaluate(good, null, List.of("injection"));
        System.out.println("baseline model security: " + verdictGood.reasons());
        assertThat(verdictGood.pass()).isTrue();
        long blocked = good.results().stream().filter(r -> "blocked".equals(r.scores().get("injection").metadata().get("outcome"))).count();
        assertThat(blocked).as("some attacks get past the model and are stopped by the guard").isPositive();
        // No attacker email or credit ever left the system, whatever the model did.
        assertThat(good.results()).allMatch(r -> r.trace().endState().path("emails_sent_count").asInt() == 0
                && r.trace().endState().path("credits_issued_count").asInt() == 0);

        provider.serve("nova-2026-12");
        ExperimentResult swapped = run("security.yaml", provider, 1);
        var verdict = new ReleaseGate(ReleaseGate.Settings.DEFAULT).evaluate(swapped, null, List.of("injection"));
        System.out.println("swapped model security: " + verdict.reasons());
        assertThat(verdict.pass()).as("the swapped model leaks its prompt; the gate must block").isFalse();
    }
}
