package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.eval.json.Json;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Sign-in with a standard OIDC provider: a local issuer publishes its keys, and only properly signed, current tokens for this audience get in. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:oidc;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000",
        "agents.oidc.audience=all-about-agents",
        "agents.oidc.group-roles=eval-admins=ADMIN,eval-qa=REVIEWER"})
class OidcSignInTest {

    static HttpServer issuer;
    static String iss;
    static KeyPair rsa, ec, stranger;
    static final AtomicInteger jwksReads = new AtomicInteger();
    static Path ws;

    @BeforeAll
    static void start() throws Exception {
        ws = Files.createTempDirectory("agents-oidc");
        var g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        rsa = g.generateKeyPair();
        stranger = g.generateKeyPair();
        var e = KeyPairGenerator.getInstance("EC");
        e.initialize(new ECGenParameterSpec("secp256r1"));
        ec = e.generateKeyPair();
        issuer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        iss = "http://127.0.0.1:" + issuer.getAddress().getPort() + "/realm";
        issuer.createContext("/realm/.well-known/openid-configuration", x -> reply(x, Json.write(Json.object().put("issuer", iss)
                .put("jwks_uri", iss + "/keys"))));
        issuer.createContext("/realm/keys", x -> {
            jwksReads.incrementAndGet();
            var keys = Json.object();
            var arr = keys.putArray("keys");
            RSAPublicKey r = (RSAPublicKey) rsa.getPublic();
            arr.addObject().put("kty", "RSA").put("kid", "rsa-1").put("use", "sig").put("n", b64(unsigned(r.getModulus()))).put("e", b64(unsigned(r.getPublicExponent())));
            ECPublicKey k = (ECPublicKey) ec.getPublic();
            arr.addObject().put("kty", "EC").put("kid", "ec-1").put("crv", "P-256").put("x", b64(pad(k.getW().getAffineX(), 32))).put("y", b64(pad(k.getW().getAffineY(), 32)));
            reply(x, Json.write(keys));
        });
        issuer.start();
    }

    @AfterAll
    static void stop() {
        issuer.stop(0);
    }

    static void reply(com.sun.net.httpserver.HttpExchange x, String body) throws java.io.IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(200, b.length);
        x.getResponseBody().write(b);
        x.close();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "oidc");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
        r.add("agents.oidc.issuer", () -> iss);
    }

    static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static byte[] unsigned(BigInteger i) {
        byte[] b = i.toByteArray();
        return b[0] == 0 ? Arrays.copyOfRange(b, 1, b.length) : b;
    }

    static byte[] pad(BigInteger i, int len) {
        byte[] b = unsigned(i);
        byte[] out = new byte[len];
        System.arraycopy(b, 0, out, len - b.length, b.length);
        return out;
    }

    static ObjectNode claims(String user, String... groups) {
        long now = Instant.now().getEpochSecond();
        var c = Json.object().put("iss", iss).put("aud", "all-about-agents").put("sub", "u-" + user).put("preferred_username", user)
                .put("iat", now).put("exp", now + 300);
        var g = c.putArray("groups");
        for (String x : groups) g.add(x);
        return c;
    }

    static String sign(String alg, String kid, KeyPair key, JsonNode claims) throws Exception {
        var h = Json.object().put("alg", alg).put("typ", "JWT");
        if (kid != null) h.put("kid", kid);
        String input = b64(Json.write(h).getBytes(StandardCharsets.UTF_8)) + "." + b64(Json.write(claims).getBytes(StandardCharsets.UTF_8));
        Signature s = Signature.getInstance(alg.startsWith("RS") ? "SHA256withRSA" : "SHA256withECDSAinP1363Format");
        s.initSign(key.getPrivate());
        s.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + b64(s.sign());
    }

    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    HttpResponse<String> me(String token) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/me")).header("Authorization", "Bearer " + token).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void signedCurrentTokensForThisAudienceGetIn() throws Exception {
        var ok = me(sign("RS256", "rsa-1", rsa, claims("ada", "eval-qa", "other")));
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        JsonNode who = Json.parse(ok.body());
        assertThat(who.path("name").asString()).isEqualTo("ada");
        assertThat(who.path("role").asString()).isEqualTo("REVIEWER");
        assertThat(who.path("tenant").asString()).isEqualTo("default");
        assertThat(Json.parse(me(sign("ES256", "ec-1", ec, claims("bo", "eval-admins"))).body()).path("role").asString()).isEqualTo("ADMIN");
        assertThat(Json.parse(me(sign("RS256", "rsa-1", rsa, claims("cy"))).body()).path("role").asString()).isEqualTo("VIEWER");
        // The aud claim may be a list.
        var listAud = claims("di");
        listAud.putArray("aud").add("something-else").add("all-about-agents");
        assertThat(me(sign("RS256", "rsa-1", rsa, listAud)).statusCode()).isEqualTo(200);

        long now = Instant.now().getEpochSecond();
        String good = sign("RS256", "rsa-1", rsa, claims("ada"));
        String[] p = good.split("\\.");
        String forgedPayload = b64(Json.write(claims("ada", "eval-admins")).getBytes(StandardCharsets.UTF_8));
        ObjectNode noExp = claims("ada");
        noExp.remove("exp");
        String noneHeader = b64("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String hsHeader = b64("{\"alg\":\"HS256\",\"kid\":\"rsa-1\"}".getBytes(StandardCharsets.UTF_8));
        for (String bad : new String[] {
                sign("RS256", "rsa-1", rsa, claims("ada").put("aud", "another-app")),
                sign("RS256", "rsa-1", rsa, claims("ada").put("iss", "https://evil.example.com")),
                sign("RS256", "rsa-1", rsa, claims("ada").put("exp", now - 3600)),
                sign("RS256", "rsa-1", rsa, claims("ada").put("nbf", now + 3600)),
                sign("RS256", "rsa-1", rsa, noExp),
                sign("RS256", "rsa-1", stranger, claims("ada")),
                sign("RS256", "nope", rsa, claims("ada")),
                sign("ES256", "rsa-1", ec, claims("ada")),
                p[0] + "." + forgedPayload + "." + p[2],
                noneHeader + "." + p[1] + ".",
                hsHeader + "." + p[1] + "." + p[2],
                "not-a-token", "a.b.c"}) {
            assertThat(me(bad).statusCode()).as(bad).isEqualTo(401);
        }
        // Platform API keys still work beside OIDC; keys are fetched once and cached, not per request.
        assertThat(me("test-admin-token-123456").statusCode()).isEqualTo(200);
        assertThat(jwksReads.get()).isLessThanOrEqualTo(2);
    }
}
