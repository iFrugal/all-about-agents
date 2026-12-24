package com.lazydevs.agents.server.harness;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.lazydevs.agents.api.store.AgentRunStore;
import com.lazydevs.agents.runtime.run.RunExecutor;

/**
 * Keeps agentic runs honest across restarts, database-backed: each server process has an owner id and reports the
 * runs it is executing every {@code agents.runs.agentic-heartbeat-ms}. A run nobody has reported for
 * {@code agents.runs.agentic-stale-after} (its server stopped or crashed) is marked interrupted instead of showing
 * "running" forever, and can be started again from its stored task. Runs are restarted from the beginning, not
 * resumed mid-way: a durable executor such as Temporal would plug in as a {@link RunExecutor}.
 */
@Component
// Only the server watches runs: a CLI command must not open the database the server is using.
@org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
public class DurableRuns {

    public static final String REASON = "The server running this stopped before it finished. Start it again to rerun the task.";
    private static final Logger log = LoggerFactory.getLogger(DurableRuns.class);

    private final String owner;
    private final AgentRunStore runs;
    private final RunExecutor executor;
    private final Duration staleAfter;

    public DurableRuns(AgentRunStore runs, RunExecutor executor, @Value("${agents.runs.agentic-stale-after:PT2M}") Duration staleAfter) {
        byte[] b = new byte[6];
        new SecureRandom().nextBytes(b);
        this.owner = "node-" + HexFormat.of().formatHex(b);
        this.runs = runs;
        this.executor = executor;
        this.staleAfter = staleAfter;
    }

    public String owner() {
        return owner;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStart() {
        tick();
    }

    @Scheduled(fixedDelayString = "${agents.runs.agentic-heartbeat-ms:30000}", initialDelayString = "${agents.runs.agentic-heartbeat-ms:30000}")
    public void tick() {
        try {
            runs.heartbeat(owner, executor.running());
            int n = runs.interruptStale(Timestamp.from(Instant.now().minus(staleAfter)), REASON);
            if (n > 0) log.warn("Marked {} agentic run(s) interrupted: their server stopped", n);
        } catch (RuntimeException e) {
            log.warn("Could not check agentic runs: {}", e.getMessage());
        }
    }
}
