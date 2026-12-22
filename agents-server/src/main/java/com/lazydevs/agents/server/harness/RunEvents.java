package com.lazydevs.agents.server.harness;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;

/**
 * Live events of the agentic runs on this node, for streaming to a browser. Each run keeps its recent events, so a
 * viewer that connects late (or reconnects with Last-Event-ID) gets what it missed. Events stay in memory: a viewer
 * on another node sees the run's stored state instead, and finished runs are forgotten after {@code keep}.
 */
@Component
public class RunEvents {

    /** {@code seq} counts from 1 within a run, and is the SSE event id. */
    public record Event(long seq, String type, JsonNode data, Instant at) {}

    /** Receives events of one run. Return false (or throw) to unsubscribe. */
    @FunctionalInterface
    public interface Subscriber {
        boolean send(Event e) throws IOException;
    }

    public static final String FINISHED = "finished";

    private final int maxEvents;
    private final Duration keep;
    private final Clock clock;
    private final Map<String, Stream> runs = new ConcurrentHashMap<>();

    @Autowired
    public RunEvents(@Value("${agents.runs.events.max-per-run:5000}") int maxEvents,
                     @Value("${agents.runs.events.keep:PT10M}") Duration keep) {
        this(maxEvents, keep, Clock.systemUTC());
    }

    RunEvents(int maxEvents, Duration keep, Clock clock) {
        this.maxEvents = maxEvents;
        this.keep = keep;
        this.clock = clock;
    }

    private final class Stream {
        final String tenant;
        final ArrayDeque<Event> recent = new ArrayDeque<>();
        final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();
        long seq;
        Instant finishedAt;

        Stream(String tenant) {
            this.tenant = tenant;
        }
    }

    /** Starts recording a run's events. */
    public void open(String tenant, String runId) {
        prune();
        runs.putIfAbsent(runId, new Stream(tenant));
    }

    public void publish(String runId, String type, JsonNode data) {
        Stream s = runs.get(runId);
        if (s == null) return;
        Event e;
        List<Subscriber> to;
        synchronized (s) {
            if (s.finishedAt != null) return;
            e = new Event(++s.seq, type, data, clock.instant());
            s.recent.addLast(e);
            // Keep the newest events; the first one ("started") is kept for context.
            while (s.recent.size() > maxEvents) {
                Event first = s.recent.pollFirst();
                if (first.seq() == 1) {
                    s.recent.pollFirst();
                    s.recent.addFirst(first);
                }
            }
            if (FINISHED.equals(type)) s.finishedAt = e.at();
            to = new ArrayList<>(s.subscribers);
        }
        for (Subscriber sub : to) deliver(s, sub, e);
    }

    /**
     * Sends the events after {@code afterSeq}, then each new one, until the run finishes. Returns false when this
     * node has no events for the run (it ran elsewhere, or long ago).
     */
    public boolean subscribe(String tenant, String runId, long afterSeq, Subscriber sub) {
        Stream s = runs.get(runId);
        if (s == null || !s.tenant.equals(tenant)) return false;
        List<Event> missed;
        synchronized (s) {
            missed = s.recent.stream().filter(e -> e.seq() > afterSeq).toList();
            if (s.finishedAt == null) s.subscribers.add(sub);
        }
        for (Event e : missed) {
            if (!deliver(s, sub, e)) break;
        }
        return true;
    }

    public void unsubscribe(String runId, Subscriber sub) {
        Stream s = runs.get(runId);
        if (s != null) s.subscribers.remove(sub);
    }

    /** Events this node holds for the run, oldest first (for tests and diagnostics). */
    public List<Event> recent(String tenant, String runId) {
        Stream s = runs.get(runId);
        if (s == null || !s.tenant.equals(tenant)) return List.of();
        synchronized (s) {
            return List.copyOf(s.recent);
        }
    }

    private boolean deliver(Stream s, Subscriber sub, Event e) {
        boolean keepGoing;
        try {
            keepGoing = sub.send(e);
        } catch (IOException | RuntimeException ex) {
            keepGoing = false;
        }
        if (!keepGoing || FINISHED.equals(e.type())) s.subscribers.remove(sub);
        return keepGoing;
    }

    private void prune() {
        Instant cutoff = clock.instant().minus(keep);
        runs.values().removeIf(s -> {
            synchronized (s) {
                return s.finishedAt != null && s.finishedAt.isBefore(cutoff);
            }
        });
    }
}
