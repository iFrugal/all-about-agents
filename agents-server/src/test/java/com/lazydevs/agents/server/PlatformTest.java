package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.server.platform.Retention;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.demo.DemoKit;

/** Phase 3: single sign-on through a proxy, UI security headers, usage metering and quotas, retention. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:platform;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.sso.proxy-secret=proxy-secret-0123456789abcdef",
        "agents.sso.group-roles=eval-admins=ADMIN,eval-qa=REVIEWER,eval-eng=EDITOR",
        "agents.limits.case-runs-per-day=60",
        "agents.retention.trace-days=30",
        "agents.retention.experiment-days=90",
        "agents.canary.tick-ms=3600000"})
class PlatformTest {

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-platform");
        DemoKit.write(ws);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "platform");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired JdbcClient jdbc;
    @Autowired Retention retention;
    final HttpClient http = HttpClient.newHttpClient();

    HttpResponse<String> call(String method, String path, Map<String, String> headers, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json");
        headers.forEach(b::header);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    static Map<String, String> sso(String secret, String user, String groups, String tenant) {
        return Map.of("X-Agents-Proxy-Secret", secret, "X-Forwarded-User", user, "X-Forwarded-Groups", groups, "X-Forwarded-Tenant", tenant);
    }

    static final String SECRET = "proxy-secret-0123456789abcdef";

    @Test
    void ssoHeadersAreTrustedOnlyWithTheProxySecret() throws Exception {
        var forged = call("GET", "/api/v1/me", sso("wrong-secret-0123456789abcdef", "mallory", "eval-admins", "acme"), null);
        assertThat(forged.statusCode()).isEqualTo(401);
        var noSecret = call("GET", "/api/v1/me", Map.of("X-Forwarded-User", "mallory", "X-Forwarded-Groups", "eval-admins"), null);
        assertThat(noSecret.statusCode()).isEqualTo(401);

        var qa = Json.parse(call("GET", "/api/v1/me", sso(SECRET, "dana@acme.test", "staff,eval-qa", "acme"), null).body());
        assertThat(qa.path("role").asString()).isEqualTo("REVIEWER");
        assertThat(qa.path("tenant").asString()).isEqualTo("acme");
        var plain = Json.parse(call("GET", "/api/v1/me", sso(SECRET, "sam@acme.test", "staff", "acme"), null).body());
        assertThat(plain.path("role").asString()).isEqualTo("VIEWER");
        // A reviewer cannot run the gate or read the audit log.
        assertThat(call("POST", "/api/v1/gate", sso(SECRET, "dana@acme.test", "eval-qa", "acme"), "{\"config\":\"security.yaml\"}").statusCode()).isEqualTo(403);
        assertThat(call("GET", "/api/v1/audit", sso(SECRET, "dana@acme.test", "eval-qa", "acme"), null).statusCode()).isEqualTo(403);
    }

    @Test
    void uiIsServedWithAStrictContentSecurityPolicy() throws Exception {
        var page = call("GET", "/", Map.of(), null);
        assertThat(page.statusCode()).isEqualTo(200);
        String csp = page.headers().firstValue("Content-Security-Policy").orElse("");
        assertThat(csp).contains("script-src 'self'", "frame-ancestors 'none'").doesNotContain("unsafe-inline", "unsafe-eval");
        assertThat(page.headers().firstValue("Cache-Control").orElse("")).contains("no-cache");
        // The policy blocks inline code, so the page may only point at files.
        assertThat(page.body()).doesNotContain("<style").doesNotContainPattern("<script(?![^>]*\\bsrc=)");
        var src = java.util.regex.Pattern.compile("<script[^>]*src=\"(/assets/[^\"]+)\"").matcher(page.body());
        assertThat(src.find()).isTrue();
        var js = call("GET", src.group(1), Map.of(), null);
        assertThat(js.statusCode()).isEqualTo(200);
        assertThat(js.headers().firstValue("Cache-Control").orElse("")).contains("immutable");
    }

    @Test
    void uiPagesOpenDirectlyAndApiPathsNeverFallBackToThePage() throws Exception {
        assertThat(call("GET", "/agents/claims-intake/setup", Map.of(), null).body()).contains("<div id=\"root\">");
        assertThat(call("GET", "/assets/missing.js", Map.of(), null).statusCode()).isEqualTo(404);
        assertThat(call("GET", "/api/v1/no-such-thing", Map.of(), null).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/%2e%2e/application.yaml", Map.of(), null).statusCode()).isIn(400, 404);
    }

    @Test
    void usageIsMeteredAndTheDailyQuotaStopsRuns() throws Exception {
        Map<String, String> eng = sso(SECRET, "eli@quota.test", "eval-eng", "quota");
        // security.yaml is 12 cases x 3 trials = 36 case runs; the limit is 60 a day.
        assertThat(call("POST", "/api/v1/gate", eng, "{\"config\":\"security.yaml\"}").statusCode()).isIn(200, 409);
        var usage = Json.parse(call("GET", "/api/v1/usage", eng, null).body());
        assertThat(usage.path("days").get(0).path("caseRuns").asInt()).isEqualTo(36);
        assertThat(usage.path("days").get(0).path("runs").asInt()).isEqualTo(1);
        var blocked = call("POST", "/api/v1/gate", eng, "{\"config\":\"security.yaml\"}");
        assertThat(blocked.statusCode()).isEqualTo(429);
        assertThat(blocked.body()).contains("quota");
        // Other tenants have their own quota.
        assertThat(call("POST", "/api/v1/gate", sso(SECRET, "fay@other.test", "eval-eng", "other"), "{\"config\":\"security.yaml\"}").statusCode()).isIn(200, 409);
    }

    @Test
    void retentionKeepsBaselinesAndLabeledRunsAndIsAudited() throws Exception {
        String t = "ret";
        for (String id : new String[] {"old-a", "old-pinned", "new-a"}) {
            jdbc.sql("insert into experiments (id, tenant_id, name, result_json, created_at) values (?, ?, 'x', '{}', ?)")
                    .params(id, t, java.sql.Timestamp.from(id.startsWith("old") ? Instant.now().minusSeconds(200L * 86400) : Instant.now())).update();
        }
        jdbc.sql("insert into baselines (tenant_id, name, experiment_id) values (?, 'prod', 'old-pinned')").param(t).update();
        jdbc.sql("insert into traces (id, tenant_id, source, case_id, trace_json, received_at) values ('tr-old', ?, 'otel', 'c', '{}', ?)")
                .params(t, java.sql.Timestamp.from(Instant.now().minusSeconds(40L * 86400))).update();
        jdbc.sql("insert into traces (id, tenant_id, source, case_id, trace_json) values ('tr-new', ?, 'otel', 'c', '{}')").param(t).update();

        var plan = retention.plan(t, Instant.now());
        assertThat(plan.traces()).isEqualTo(1);
        assertThat(plan.experiments()).isEqualTo(1);
        retention.purge(t, "test", Instant.now());
        assertThat(jdbc.sql("select id from experiments where tenant_id = ? order by id").param(t).query(String.class).list())
                .containsExactly("new-a", "old-pinned");
        assertThat(jdbc.sql("select id from traces where tenant_id = ?").param(t).query(String.class).list()).containsExactly("tr-new");
        assertThat(jdbc.sql("select action from platform_audit where tenant_id = ?").param(t).query(String.class).list()).contains("retention.purge");
    }
}
