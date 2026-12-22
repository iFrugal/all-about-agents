package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/** State of agentic runs, so a run can be looked up and listed after it started. Scoped by tenant. */
public interface AgentRunStore {

    record RunState(String id, String agent, String status, String answer, String traceId, Timestamp createdAt, Timestamp finishedAt) {}

    void started(String id, String tenant, String agent, String actor);

    /** Changes the status of a run that has not finished, such as to "waiting_approval" and back to "running". */
    void status(String id, String status);

    void finished(String id, String status, String answer, String traceId);

    Optional<RunState> find(String tenant, String id);

    /** Newest first; {@code agent} limits it to one agent, any version, and null means every agent. */
    List<RunState> list(String tenant, String agent, int limit);
}
