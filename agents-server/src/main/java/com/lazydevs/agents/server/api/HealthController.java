package com.lazydevs.agents.server.api;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.lazydevs.agents.server.health.HealthMonitor;

/**
 * Health for load balancers and orchestrators. Open to anyone who can reach the server, because probes carry no
 * credentials, so the answer is only up or down; the reason goes to the log.
 */
@RestController
public class HealthController {

    record Health(String status, Map<String, String> checks) {}

    record Live(String status) {}

    private final HealthMonitor monitor;

    public HealthController(HealthMonitor monitor) {
        this.monitor = monitor;
    }

    /** Can this server do its work? For readiness: 503 takes it out of rotation until its dependencies are back. */
    @GetMapping({"/health", "/healthz"})
    ResponseEntity<Health> health() {
        var checks = new LinkedHashMap<String, String>();
        monitor.check().forEach((name, up) -> checks.put(name, status(up)));
        boolean up = !checks.containsValue(status(false));
        return json(up ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE, new Health(status(up), checks));
    }

    /** Does the process answer? For liveness: looks at nothing else, since a restart does not fix a stopped database. */
    @GetMapping("/health/live")
    ResponseEntity<Live> live() {
        return json(HttpStatus.OK, new Live(status(true)));
    }

    /** The content type is fixed, so a probe or a browser that asks for HTML gets JSON too. */
    private static <T> ResponseEntity<T> json(HttpStatus status, T body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).cacheControl(CacheControl.noStore()).body(body);
    }

    private static String status(boolean up) {
        return up ? "up" : "down";
    }
}
