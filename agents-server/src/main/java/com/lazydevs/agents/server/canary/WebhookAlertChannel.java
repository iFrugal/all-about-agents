package com.lazydevs.agents.server.canary;

import com.lazydevs.agents.api.alert.AlertChannel;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.EgressGuard;

/** Posts alerts to the schedule's webhook. Hosts must be on agents.alerts.allowed-hosts; no redirects are followed. */
@Component
public class WebhookAlertChannel implements AlertChannel {

    private static final Logger log = LoggerFactory.getLogger(WebhookAlertChannel.class);

    private final EgressGuard egress;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public WebhookAlertChannel(@Value("${agents.alerts.allowed-hosts:}") String allowedHosts) {
        List<String> hosts = Arrays.stream(allowedHosts.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
        this.egress = new EgressGuard(hosts, false, true);
    }

    @Override
    public void send(Alert a) {
        if (a.webhook() == null || a.webhook().isBlank()) return;
        URI uri = URI.create(a.webhook());
        var check = egress.check(uri);
        if (!check.allowed()) {
            log.warn("alert {} not sent: {}", a.id(), check.reason());
            return;
        }
        var body = Json.object().put("alert", a.id()).put("schedule", a.schedule()).put("experiment", a.experimentId())
                .put("label", a.label()).put("text", a.headline());
        try {
            var resp = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(Json.write(body))).build(),
                    HttpResponse.BodyHandlers.discarding());
            log.info("alert {} sent, HTTP {}", a.id(), resp.statusCode());
        } catch (Exception e) {
            log.warn("alert {} webhook failed: {}", a.id(), e.getClass().getSimpleName());
        }
    }
}
