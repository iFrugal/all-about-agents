package com.lazydevs.agents.server.canary;

import com.lazydevs.agents.api.alert.AlertChannel;
import com.lazydevs.agents.api.alert.AlertChannel.Delivery.Status;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.EgressGuard;

/**
 * Posts alerts to the schedule's webhook. Hosts must be on agents.alerts.allowed-hosts; no redirects are followed. A
 * network error or a 5xx answer is tried again twice, after short waits, so a delivery takes 20 seconds at most.
 */
@Component
public class WebhookAlertChannel implements AlertChannel {

    private static final Logger log = LoggerFactory.getLogger(WebhookAlertChannel.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final EgressGuard egress;
    private final List<Duration> waits;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();

    @Autowired
    public WebhookAlertChannel(@Value("${agents.alerts.allowed-hosts:}") String allowedHosts) {
        this(new EgressGuard(Arrays.stream(allowedHosts.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList(), false, true),
                List.of(Duration.ofSeconds(1), Duration.ofSeconds(3)));
    }

    /** @param waits how long to wait before each further attempt */
    WebhookAlertChannel(EgressGuard egress, List<Duration> waits) {
        this.egress = egress;
        this.waits = List.copyOf(waits);
    }

    @Override
    public String problem(String webhook) {
        String refused = refused(webhook);
        return refused == null ? null : "alerts cannot be sent to this webhook: " + refused
                + ". The hosts that may receive alerts are set in AGENTS_ALERT_HOSTS (agents.alerts.allowed-hosts)";
    }

    private String refused(String webhook) {
        try {
            var check = egress.check(URI.create(webhook.strip()));
            return check.allowed() ? null : check.reason();
        } catch (IllegalArgumentException e) {
            // The parser's message quotes the URL, which may hold a secret.
            return "it is not a valid URL";
        }
    }

    @Override
    public void send(Alert a) {
        deliver(a);
    }

    @Override
    public Delivery deliver(Alert a) {
        if (a.webhook() == null || a.webhook().isBlank()) return Delivery.NOWHERE;
        String refused = refused(a.webhook());
        if (refused != null) {
            log.warn("alert {} not sent: {}", a.id(), refused);
            return new Delivery(Status.REFUSED, refused);
        }
        var body = Json.object().put("alert", a.id()).put("schedule", a.schedule()).put("experiment", a.experimentId())
                .put("label", a.label()).put("text", a.headline());
        var request = HttpRequest.newBuilder(URI.create(a.webhook().strip())).timeout(TIMEOUT)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(Json.write(body))).build();
        String failure = null;
        int attempts = 0;
        try {
            while (attempts <= waits.size()) {
                if (attempts > 0) Thread.sleep(waits.get(attempts - 1));
                attempts++;
                try {
                    int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
                    if (status >= 200 && status < 300) {
                        log.info("alert {} sent, HTTP {}", a.id(), status);
                        return new Delivery(Status.SENT, "HTTP " + status);
                    }
                    failure = "HTTP " + status;
                    // The receiver understood the request and said no: asking again gives the same answer.
                    if (status < 500) break;
                } catch (IOException e) {
                    failure = "no answer (" + e.getClass().getSimpleName() + ")";
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = "the server stopped while sending";
        }
        String detail = attempts > 1 ? failure + ", tried " + attempts + " times" : failure;
        log.warn("alert {} webhook failed: {}", a.id(), detail);
        return new Delivery(Status.FAILED, detail);
    }
}
