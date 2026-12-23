package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import com.lazydevs.agents.runtime.agentic.RunStatus;

/** State of agentic runs, so a run can be looked up and listed after it started. Scoped by tenant. */
public interface AgentRunStore {

    record RunState(String id, String agent, RunStatus status, String answer, String traceId, Timestamp createdAt, Timestamp finishedAt) {}

    void started(String id, String tenant, String agent, String actor);

    /** What a run needs to be started again: its task and the access groups it ran with. */
    record Restart(String task, java.util.Set<String> groups, String actor) {}

    /**
     * Starts a run that can be found again after a restart: {@code owner} names the server process running it,
     * which reports it alive with {@link #heartbeat}.
     */
    default void started(String id, String tenant, String agent, String actor, String task, java.util.Set<String> groups, String owner) {
        started(id, tenant, agent, actor);
    }

    /** The owner is still running these runs. */
    default void heartbeat(String owner, java.util.Collection<String> ids) {}

    /**
     * Marks unfinished runs whose owner has not reported them since {@code staleBefore} as interrupted, with
     * {@code reason} as the answer. Returns how many.
     */
    default int interruptStale(Timestamp staleBefore, String reason) {
        return 0;
    }

    default Optional<Restart> restart(String tenant, String id) {
        return Optional.empty();
    }

    /** Changes the status of a run that has not finished, such as to waiting_approval and back to running. */
    void status(String id, RunStatus status);

    void finished(String id, RunStatus status, String answer, String traceId);

    Optional<RunState> find(String tenant, String id);

    /** Newest first; {@code agent} limits it to one agent, any version, and null means every agent. */
    List<RunState> list(String tenant, String agent, int limit);
}
