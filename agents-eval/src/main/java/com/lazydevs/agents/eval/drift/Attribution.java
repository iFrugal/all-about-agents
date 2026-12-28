package com.lazydevs.agents.eval.drift;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.lazydevs.agents.eval.dataset.Dataset;
import com.lazydevs.agents.eval.model.VersionStamp;

/**
 * Decides whose change caused a score shift by comparing the version stamps of two runs.
 *
 * <p>INTERNAL: something the team controls changed (agent version, config, dataset, scorers, tools).
 * JUDGE: only the judge model or judge prompt changed, so the scores moved but the agent may not have.
 * EXTERNAL: none of the team's versions changed. If the provider reported a different model or fingerprint,
 * that is named; otherwise behavior changed behind an unchanged model id.
 */
public final class Attribution {

    public enum Label { INTERNAL, JUDGE, EXTERNAL }

    public record Result(Label label, List<String> internalChanges, List<String> judgeChanges,
                         List<String> externalEvidence) {
        public String summary() {
            return switch (label) {
                case INTERNAL -> "internal: " + String.join("; ", internalChanges);
                case JUDGE -> "judge changed: " + String.join("; ", judgeChanges);
                case EXTERNAL -> "external: no team-side version changed"
                        + (externalEvidence.isEmpty() ? "" : "; " + String.join("; ", externalEvidence));
            };
        }
    }

    private Attribution() {}

    public static Result attribute(VersionStamp base, VersionStamp cur) {
        List<String> internal = new ArrayList<>();
        diff(internal, "agent version", base.agentVersion(), cur.agentVersion());
        diff(internal, "experiment config", base.configHash(), cur.configHash());
        // A day-to-day run and a gate run use the same dataset, one without its holdout cases. Only shared cases are compared.
        diff(internal, "dataset", Dataset.fullHash(base.datasetHash()), Dataset.fullHash(cur.datasetHash()));
        diff(internal, "scorers", base.scorerVersions(), cur.scorerVersions());
        diff(internal, "tool versions", base.toolVersions(), cur.toolVersions());
        diff(internal, "platform", base.platformVersion(), cur.platformVersion());
        List<String> judge = new ArrayList<>();
        diff(judge, "judge model", base.judgeModel(), cur.judgeModel());
        diff(judge, "judge prompt", base.judgePromptVersion(), cur.judgePromptVersion());
        List<String> external = new ArrayList<>();
        if (!base.observedModels().equals(cur.observedModels())) {
            external.add("provider-reported model changed from " + base.observedModels() + " to " + cur.observedModels());
        } else {
            external.add("provider reports the same model id " + cur.observedModels());
        }
        Label label = !internal.isEmpty() ? Label.INTERNAL : !judge.isEmpty() ? Label.JUDGE : Label.EXTERNAL;
        return new Result(label, internal, judge, external);
    }

    private static void diff(List<String> out, String what, Object a, Object b) {
        if (!Objects.equals(a, b)) {
            out.add(what + " " + a + " -> " + b);
        }
    }
}
