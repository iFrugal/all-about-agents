package dev.agentrel.app.canary;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import dev.agentrel.core.drift.DriftDetector;
import dev.agentrel.core.json.Json;
import dev.agentrel.core.security.EgressGuard;

/**
 * Records drift alerts and posts them to a webhook. Webhook hosts must be on the alert allowlist, and the
 * payload carries ids, labels and counts only: no traces, outputs or customer data leave the platform.
 */
@Component
public class AlertSink {

    private static final Logger log = LoggerFactory.getLogger(AlertSink.class);

    private final JdbcClient jdbc;
    private final EgressGuard egress;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public AlertSink(JdbcClient jdbc, @Value("${aeval.alerts.allowed-hosts:}") String allowedHosts) {
        this.jdbc = jdbc;
        List<String> hosts = Arrays.stream(allowedHosts.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
        this.egress = new EgressGuard(hosts, false, true);
    }

    public String record(String tenant, String schedule, String experimentId, String baselineId, DriftDetector.Report r, String webhook) {
        String id = "al_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        var detail = Json.object();
        detail.put("attribution", r.attribution().summary());
        detail.put("pValue", r.pValue());
        detail.put("baselineRate", r.baselineRate());
        detail.put("currentRate", r.currentRate());
        var flipped = detail.putArray("flippedCases");
        DriftDetector.flipped(r).forEach(flipped::add);
        jdbc.sql("insert into alerts (id, tenant_id, schedule_name, experiment_id, baseline_id, label, headline, detail_json) values (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, tenant, schedule, experimentId, baselineId, r.attribution().label().name(), r.headline(), Json.write(detail))
                .update();
        if (webhook != null && !webhook.isBlank()) {
            send(webhook, id, schedule, experimentId, r);
        }
        return id;
    }

    private void send(String webhook, String alertId, String schedule, String experimentId, DriftDetector.Report r) {
        URI uri = URI.create(webhook);
        var check = egress.check(uri);
        if (!check.allowed()) {
            log.warn("alert {} not sent: {}", alertId, check.reason());
            return;
        }
        var body = Json.object().put("alert", alertId).put("schedule", schedule).put("experiment", experimentId)
                .put("label", r.attribution().label().name()).put("text", r.headline());
        try {
            var resp = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(Json.write(body))).build(),
                    HttpResponse.BodyHandlers.discarding());
            log.info("alert {} sent, HTTP {}", alertId, resp.statusCode());
        } catch (Exception e) {
            log.warn("alert {} webhook failed: {}", alertId, e.getClass().getSimpleName());
        }
    }

    public List<java.util.Map<String, Object>> recent(String tenant, int limit) {
        return jdbc.sql("select id, schedule_name, experiment_id, baseline_id, label, headline, created_at from alerts where tenant_id = ? order by created_at desc limit ?")
                .params(tenant, limit).query().listOfRows();
    }
}
