package com.lazydevs.agents.server.canary;

import com.lazydevs.agents.api.alert.AlertChannel;
import com.lazydevs.agents.api.alert.AlertChannel.Delivery;
import com.lazydevs.agents.api.store.ScheduleStore;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SecretRedactor;

/**
 * Records alerts, about a drop or a check that could not tell, and hands each one to every {@link AlertChannel} bean (the webhook channel is built in).
 * A failing channel never stops the others or the canary.
 */
@Component
public class AlertSink {

    private static final Logger log = LoggerFactory.getLogger(AlertSink.class);

    private static final int MAX_DETAIL = 300;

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
                Json.write(detail), null, null, null));
        var alert = new AlertChannel.Alert(id, tenant, schedule, experimentId, label, r.headline(), webhook);
        Delivery delivery = deliver(alert);
        store.delivered(tenant, id, delivery.status().name(), delivery.detail());
        return id;
    }

    /** Records an alert raised by a scheduled judge check, labeled JUDGE, and sends it like a drift alert. */
    public String recordJudge(String tenant, String check, String headline, tools.jackson.databind.node.ObjectNode detail, String webhook) {
        String id = "al_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        store.saveAlert(new ScheduleStore.Alert(id, tenant, check, null, null, "JUDGE", headline, Json.write(detail), null, null, null));
        Delivery delivery = deliver(new AlertChannel.Alert(id, tenant, check, null, "JUDGE", headline, webhook));
        store.delivered(tenant, id, delivery.status().name(), delivery.detail());
        return id;
    }

    /** Hands the alert to every channel. The result is the worst of theirs, because that is the one someone must act on. */
    private Delivery deliver(AlertChannel.Alert alert) {
        Delivery worst = Delivery.NOWHERE;
        for (AlertChannel c : channels) {
            Delivery d;
            try {
                d = c.deliver(alert);
                if (d == null) d = Delivery.SENT;
            } catch (RuntimeException e) {
                log.warn("alert {} channel {} failed: {}", alert.id(), c.getClass().getSimpleName(), e.getClass().getSimpleName());
                d = new Delivery(Delivery.Status.FAILED, c.getClass().getSimpleName() + " failed");
            }
            if (d.status().compareTo(worst.status()) > 0) worst = d;
        }
        String detail = worst.detail() == null ? null : SecretRedactor.global().redact(worst.detail());
        return new Delivery(worst.status(), detail != null && detail.length() > MAX_DETAIL ? detail.substring(0, MAX_DETAIL) : detail);
    }

    /** Refuses a webhook that no channel would deliver to. */
    public void checkWebhook(String webhook) {
        List<String> problems = channels.stream().map(c -> c.problem(webhook)).toList();
        if (!problems.isEmpty() && problems.stream().allMatch(Objects::nonNull)) throw new IllegalArgumentException(problems.getFirst());
    }

    /**
     * One recorded alert. {@code label} says whose change it was: INTERNAL, JUDGE or EXTERNAL, or null when the check could not tell.
     * {@code delivery} says whether it was sent, and is null for alerts from before that was recorded.
     */
    public record AlertRow(String id, String scheduleName, String experimentId, String baselineId, String label, String headline,
                           java.sql.Timestamp createdAt, Delivery.Status delivery, String deliveryDetail) {}

    public List<AlertRow> recent(String tenant, int limit) {
        return store.alerts(tenant, limit).stream()
                .map(a -> new AlertRow(a.id(), a.scheduleName(), a.experimentId(), a.baselineId(), a.label(), a.headline(), a.createdAt(),
                        a.delivery() == null ? null : Delivery.Status.valueOf(a.delivery()), a.deliveryDetail())).toList();
    }
}
