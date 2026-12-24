package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** What the web UI is told and allowed when no identity provider is set, and the settings that must stop a start. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:uiconfig;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000"})
class UiConfigTest {

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-ui-config");
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "uiconfig");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired Environment env;

    static HttpResponse<String> config(int port) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/config.json")).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** Another server on the same database, with more settings. */
    String[] server(String... more) {
        List<String> args = new ArrayList<>();
        for (String k : List.of("spring.datasource.url", "spring.datasource.username", "spring.datasource.password", "spring.flyway.schemas",
                "agents.workspace", "agents.home", "agents.api.token", "agents.canary.tick-ms")) {
            String v = env.getProperty(k);
            if (v != null) args.add("--" + k + "=" + v);
        }
        args.add("--server.port=0");
        args.addAll(List.of(more));
        return args.toArray(String[]::new);
    }

    @Test
    void withoutAProviderThereIsNoSignInAndThePolicyStaysClosed() throws Exception {
        var res = config(port);
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).isEqualTo("{\"apiBaseUrl\":\"\"}");
        assertThat(res.headers().firstValue("Cache-Control").orElse("")).isEqualTo("no-store");
        assertThat(res.headers().firstValue("Content-Security-Policy").orElse("")).isEqualTo("default-src 'none'; script-src 'self'; style-src 'self'; "
                + "img-src 'self' data:; connect-src 'self'; font-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'");
    }

    @Test
    void anApiOnlyServerHasNoUiConfig() throws Exception {
        try (var ctx = new SpringApplicationBuilder(AllAboutAgentsApplication.class).run(server("--agents.ui.enabled=false"))) {
            assertThat(config(ctx.getEnvironment().getRequiredProperty("local.server.port", Integer.class)).statusCode()).isEqualTo(404);
        }
    }

    @Test
    void halfConfiguredSignInStopsTheServer() {
        String issuer = "--agents.oidc.issuer=https://login.example.com";
        String audience = "--agents.oidc.audience=app";
        assertThatThrownBy(() -> new SpringApplicationBuilder(AllAboutAgentsApplication.class).run(server(issuer, audience)))
                .hasStackTraceContaining("agents.oidc.group-roles is required");
        assertThatThrownBy(() -> new SpringApplicationBuilder(AllAboutAgentsApplication.class).run(server(issuer, audience, "--agents.oidc.group-roles=admins")))
                .hasStackTraceContaining("'admins', which is not group=ROLE");
        assertThatThrownBy(() -> new SpringApplicationBuilder(AllAboutAgentsApplication.class).run(server("--agents.oidc.client-id=web")))
                .hasStackTraceContaining("agents.oidc.issuer is required");
    }
}
