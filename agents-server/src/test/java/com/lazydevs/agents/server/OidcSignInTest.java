package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.eval.json.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Sign-in with a standard OIDC provider: only properly signed, current tokens for this audience get in, and only with a role. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:oidc;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000",
        "agents.oidc.audience=" + TestIssuer.AUDIENCE,
        "agents.oidc.client-id=web-client",
        "agents.oidc.provider-name=Example ID",
        "agents.oidc.connect-origins=https://token.example.com",
        "agents.oidc.group-roles=eval-admins=ADMIN,eval-qa=REVIEWER,eval-all=VIEWER"})
class OidcSignInTest {

    static TestIssuer issuer;
    static Path ws;

    @BeforeAll
    static void start() throws Exception {
        ws = Files.createTempDirectory("agents-oidc");
        issuer = new TestIssuer();
    }

    @AfterAll
    static void stop() {
        issuer.close();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "oidc");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
        r.add("agents.oidc.issuer", () -> issuer.issuer);
    }

    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> me(String token) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/me")).header("Authorization", "Bearer " + token).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    String role(JsonNode claims) throws Exception {
        var res = me(issuer.token(claims));
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        return Json.parse(res.body()).path("role").asString();
    }

    @Test
    void signedCurrentTokensForThisAudienceGetIn() throws Exception {
        var ok = me(issuer.token(issuer.claims("ada", "eval-qa", "other")));
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        JsonNode who = Json.parse(ok.body());
        assertThat(who.path("name").asString()).isEqualTo("ada");
        assertThat(who.path("role").asString()).isEqualTo("REVIEWER");
        assertThat(who.path("tenant").asString()).isEqualTo("default");
        assertThat(Json.parse(me(TestIssuer.sign("ES256", "ec-1", issuer.ec.getPrivate(), issuer.claims("bo", "eval-admins"))).body()).path("role").asString())
                .isEqualTo("ADMIN");
        assertThat(role(issuer.claims("cy", "eval-all", "eval-admins", "eval-qa"))).as("the highest role counts").isEqualTo("ADMIN");
        assertThat(role(issuer.claims("di").put("groups", "eval-all"))).as("one group as a plain string").isEqualTo("VIEWER");
        // The aud claim may be a list.
        var listAud = issuer.claims("ed", "eval-all");
        listAud.putArray("aud").add("something-else").add(TestIssuer.AUDIENCE);
        assertThat(role(listAud)).isEqualTo("VIEWER");
        // Without a user name claim the person is known by e-mail, else by the provider's id for them.
        var anonymous = issuer.claims("fy", "eval-all");
        anonymous.remove("preferred_username");
        assertThat(Json.parse(me(issuer.token(anonymous)).body()).path("name").asString()).isEqualTo("u-fy");
        assertThat(Json.parse(me(issuer.token(anonymous.put("email", "fy@example.com"))).body()).path("name").asString()).isEqualTo("fy@example.com");

        // Platform API keys still work beside OIDC; keys are fetched once and cached, not per request.
        assertThat(me("test-admin-token-123456").statusCode()).isEqualTo(200);
        assertThat(issuer.reads.get()).isLessThanOrEqualTo(2);
    }

    @Test
    void badTokensAreRefusedWith401() throws Exception {
        long now = Instant.now().getEpochSecond();
        String[] p = issuer.token(issuer.claims("ada", "eval-qa")).split("\\.");
        ObjectNode noExp = issuer.claims("ada", "eval-qa");
        noExp.remove("exp");
        for (String bad : new String[] {
                issuer.token(issuer.claims("ada", "eval-qa").put("aud", "another-app")),
                issuer.token(issuer.claims("ada", "eval-qa").put("iss", "https://evil.example.com")),
                issuer.token(issuer.claims("ada", "eval-qa").put("exp", now - 3600)),
                issuer.token(issuer.claims("ada", "eval-qa").put("nbf", now + 3600)),
                issuer.token(noExp),
                TestIssuer.sign("RS256", "rsa-1", TestIssuer.rsaKey().getPrivate(), issuer.claims("ada", "eval-qa")),
                TestIssuer.sign("RS256", "nope", issuer.rsa.getPrivate(), issuer.claims("ada", "eval-qa")),
                TestIssuer.sign("ES256", "rsa-1", issuer.ec.getPrivate(), issuer.claims("ada", "eval-qa")),
                TestIssuer.sign((ObjectNode) Json.object().put("alg", "RS256").put("kid", "rsa-1").set("crit", Json.array().add("exp")),
                        issuer.rsa.getPrivate(), issuer.claims("ada", "eval-qa")),
                p[0] + "." + TestIssuer.b64(Json.write(issuer.claims("ada", "eval-admins"))) + "." + p[2],
                TestIssuer.b64("{\"alg\":\"none\"}") + "." + p[1] + ".",
                TestIssuer.b64("{\"alg\":\"HS256\",\"kid\":\"rsa-1\"}") + "." + p[1] + "." + p[2],
                // Without a role, but not genuine either: that must not be told apart from any other bad token.
                issuer.token(issuer.claims("ada").put("exp", now - 3600)),
                "not-a-token", "a.b.c"}) {
            assertThat(me(bad).statusCode()).as(bad).isEqualTo(401);
        }
    }

    @Test
    void aSignInWithoutARoleIsRefusedInWordsForThePerson() throws Exception {
        var noClaim = issuer.claims("ada");
        noClaim.remove("groups");
        var odd = issuer.claims("ada");
        odd.putArray("groups").add(1).addObject().put("eval-admins", true);
        for (JsonNode claims : List.of(issuer.claims("ada"), issuer.claims("ada", "other", "EVAL-ADMINS", ""), noClaim, odd,
                issuer.claims("ada").put("groups", "eval-admins,eval-qa"))) {
            var res = me(issuer.token(claims));
            assertThat(res.statusCode()).as(claims.toString()).isEqualTo(403);
            assertThat(res.headers().firstValue("Content-Type").orElse("")).startsWith("application/json");
            assertThat(res.headers().firstValue("Cache-Control").orElse("")).isEqualTo("no-store");
            JsonNode body = Json.parse(res.body());
            assertThat(body.size()).isEqualTo(1);
            assertThat(body.path("error").asString()).isEqualTo("You are signed in, but this account has no role here. Ask an admin to give it one.");
        }
    }

    @Test
    void theUiLearnsHowToSignInAndMayTalkToTheProviderOnly() throws Exception {
        var res = get("/config.json");
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.headers().firstValue("Cache-Control").orElse("")).isEqualTo("no-store");
        var expected = Json.object().put("apiBaseUrl", "");
        expected.putObject("signIn").put("issuer", issuer.issuer).put("clientId", "web-client").put("scopes", "openid profile offline_access")
                .put("providerName", "Example ID");
        assertThat(Json.parse(res.body())).isEqualTo(expected);
        assertThat(res.headers().firstValue("Content-Security-Policy").orElse("")).isEqualTo("default-src 'none'; script-src 'self'; style-src 'self'; "
                + "img-src 'self' data:; connect-src 'self' " + issuer.issuer.replace("/realm", "") + " https://token.example.com; font-src 'self'; "
                + "base-uri 'none'; form-action 'self'; frame-ancestors 'none'");
    }
}
