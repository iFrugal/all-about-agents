package com.lazydevs.agents.server.canary;

import com.lazydevs.agents.api.alert.AlertChannel;
import com.lazydevs.agents.api.store.ScheduleStore;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.json.Json;

/**
 * Records alerts, about a drop or a check that could not tell, and hands each one to every {@link AlertChannel} bean (the webhook channel is built in).
 * A failing channel never stops the others or the canary.
 */
@Component
public class AlertSink {

    private static final Logger log = LoggerFactory.getLogger(AlertSink.class);

    private final ScheduleStore store;
    private final List<AlertChannel> channels;

    public AlertSink(ScheduleStore store, List<AlertChannel> channels) {
        this.store = store;
        this.channels = List.copyOf(channels);
    }

    public String record(String tenant, String schedule, String experimentId, String baselineId, DriftDetector.Report r, String webhook) {
        String id = "al_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        // Whose change it was is only known when there was one.
        String label = r.verdict() == DriftDetector.Verdict.INCONCLUSIVE ? null : r.attribution().label().name();
        var detail = Json.object();
        detail.put("verdict", r.verdict().name());
        detail.put("baselineErrors", r.baselineErrors());
        detail.put("currentErrors", r.currentErrors());
        detail.put("attribution", r.attribution().summary());
        detail.put("pValue", r.pValue());
        detail.put("baselineRate", r.baselineRate());
        detail.put("currentRate", r.currentRate());
        var flipped = detail.putArray("flippedCases");
        DriftDetector.flipped(r).forEach(flipped::add);
        store.saveAlert(new ScheduleStore.Alert(id, tenant, schedule, experimentId, baselineId, label, r.headline(),
                Json.write(detail), null));
        var alert = new AlertChannel.Alert(id, tenant, schedule, experimentId, label, r.headline(), webhook);
        for (AlertChannel c : channels) {
            try {
                c.send(alert);
            } catch (RuntimeException e) {
                log.warn("alert {} channel {} failed: {}", id, c.getClass().getSimpleName(), e.getClass().getSimpleName());
            }
        }
        return id;
    }

    /** One recorded alert. {@code label} says whose change it was: INTERNAL, JUDGE or EXTERNAL, or null when the check could not tell. */
    public record AlertRow(String id, String scheduleName, String experimentId, String baselineId, String label, String headline,
                           java.sql.Timestamp createdAt) {}

    public List<AlertRow> recent(String tenant, int limit) {
        return store.alerts(tenant, limit).stream()
                .map(a -> new AlertRow(a.id(), a.scheduleName(), a.experimentId(), a.baselineId(), a.label(), a.headline(), a.createdAt())).toList();
    }
}
