package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import com.lazydevs.agents.eval.model.CaseResult;

/**
 * Eval runs in progress, with a checkpoint of every finished case trial, so a run cut short by a restart or a failure
 * can resume where it stopped. Each execution holds the run under an {@code owner} token; writes from an execution
 * whose token has been replaced (a run taken over by a resume) are refused, so an old execution that wakes up cannot
 * overwrite the new one. Scoped by tenant.
 */
public interface EvalRunStore {

    enum Status {
        RUNNING, DONE, FAILED;

        public String value() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        public static Status of(String v) {
            return valueOf(v.toUpperCase(java.util.Locale.ROOT));
        }
    }

    record EvalRun(String id, String tenant, String configPath, String configHash, String datasetHash, Status status, int done, int total,
                   String experimentId, Double passRate, Integer scorerErrors, String error, String actor, String owner, Timestamp startedAt, Timestamp heartbeatAt) {}

    void create(EvalRun run);

    Optional<EvalRun> find(String tenant, String id);

    /** Newest first. */
    List<EvalRun> list(String tenant, int limit);

    /** Records progress and a heartbeat. False when {@code owner} no longer holds the run. */
    boolean progress(String tenant, String id, String owner, int done, Timestamp at);

    /** Checkpoints one finished case trial. False when {@code owner} no longer holds the run. Saving the same trial twice keeps the first. */
    boolean saveCase(String tenant, String id, String owner, CaseResult result);

    /**
     * Puts the result of a further attempt in the place of the checkpoint of the same case trial. False when there is no
     * such checkpoint or {@code owner} no longer holds the run.
     */
    boolean replaceCase(String tenant, String id, String owner, CaseResult result);

    /** The checkpointed case trials. */
    List<CaseResult> cases(String tenant, String id);

    /** Ends the run. False when {@code owner} no longer holds it. */
    boolean finish(String tenant, String id, String owner, Status status, String experimentId, Double passRate, Integer scorerErrors, String error,
                   Timestamp at);

    /**
     * Takes the run over for a resume: succeeds when it failed, or is still marked running but its last heartbeat is
     * before {@code staleBefore}. The run is running again under {@code newOwner}.
     */
    boolean claim(String tenant, String id, String newOwner, Timestamp staleBefore, Timestamp at);
}
