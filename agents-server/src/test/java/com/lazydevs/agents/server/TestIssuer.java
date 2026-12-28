package com.lazydevs.agents.server;

import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import com.lazydevs.agents.eval.json.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** A local OpenID Connect issuer: a discovery document, published keys made at run time, and tokens signed with them. */
public final class TestIssuer implements AutoCloseable {

    public static final String AUDIENCE = "all-about-agents";

    public final KeyPair rsa = rsaKey();
    public final KeyPair ec = ecKey();
    public final String issuer;
    public final AtomicInteger discoveries = new AtomicInteger();
    /** How often the keys were asked for. */
    public final AtomicInteger reads = new AtomicInteger();
    /** The key id of the RSA key. Change it to publish the key under a new id. */
    public volatile String rsaKid = "rsa-1";
    public volatile boolean down;
    public volatile boolean noKeys;
    public volatile boolean brokenKeyFirst;
    public volatile long delayMs;
    private final HttpServer http;

    public TestIssuer() throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        issuer = "http://127.0.0.1:" + http.getAddress().getPort() + "/realm";
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        http.createContext("/realm/.well-known/openid-configuration", x -> {
            discoveries.incrementAndGet();
            reply(x, Json.object().put("issuer", issuer).put("jwks_uri", issuer + "/keys"));
        });
        http.createContext("/realm/keys", x -> {
            reads.incrementAndGet();
            pause();
            reply(x, keys());
        });
        http.start();
    }

    private ObjectNode keys() {
        ObjectNode out = Json.object();
        ArrayNode arr = out.putArray("keys");
        if (noKeys) return out;
        if (brokenKeyFirst) arr.addObject().put("kty", "RSA").put("kid", "broken").put("n", "not base64 !").put("e", "AQAB");
        RSAPublicKey r = (RSAPublicKey) rsa.getPublic();
        arr.addObject().put("kty", "RSA").put("kid", rsaKid).put("use", "sig").put("n", b64(unsigned(r.getModulus()))).put("e", b64(unsigned(r.getPublicExponent())));
        ECPublicKey k = (ECPublicKey) ec.getPublic();
        arr.addObject().put("kty", "EC").put("kid", "ec-1").put("crv", "P-256").put("x", b64(pad(k.getW().getAffineX(), 32))).put("y", b64(pad(k.getW().getAffineY(), 32)));
        return out;
    }

    /** Claims of a current token for this server. */
    public ObjectNode claims(String user, String... groups) {
        long now = Instant.now().getEpochSecond();
        ObjectNode c = Json.object().put("iss", issuer).put("aud", AUDIENCE).put("sub", "u-" + user).put("preferred_username", user)
                .put("iat", now).put("exp", now + 300);
        ArrayNode g = c.putArray("groups");
        for (String x : groups) g.add(x);
        return c;
    }

    public String token(JsonNode claims) throws Exception {
        return sign("RS256", rsaKid, rsa.getPrivate(), claims);
    }

    public static String sign(String alg, String kid, PrivateKey key, JsonNode claims) throws Exception {
        ObjectNode h = Json.object().put("alg", alg).put("typ", "JWT");
        if (kid != null) h.put("kid", kid);
        return sign(h, key, claims);
    }

    public static String sign(ObjectNode header, PrivateKey key, JsonNode claims) throws Exception {
        String input = b64(Json.write(header)) + "." + b64(Json.write(claims));
        Signature s = Signature.getInstance(header.path("alg").asString().startsWith("RS") ? "SHA256withRSA" : "SHA256withECDSAinP1363Format");
        s.initSign(key);
        s.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + b64(s.sign());
    }

    public static KeyPair rsaKey() {
        try {
            var g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static KeyPair ecKey() {
        try {
            var g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            return g.generateKeyPair();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String b64(String s) {
        return b64(s.getBytes(StandardCharsets.UTF_8));
    }

    static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static byte[] unsigned(BigInteger i) {
        byte[] b = i.toByteArray();
        return b[0] == 0 ? Arrays.copyOfRange(b, 1, b.length) : b;
    }

    private static byte[] pad(BigInteger i, int len) {
        byte[] b = unsigned(i);
        byte[] out = new byte[len];
        System.arraycopy(b, 0, out, len - b.length, b.length);
        return out;
    }

    private void pause() {
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void reply(HttpExchange x, JsonNode body) throws IOException {
        byte[] b = Json.write(body).getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(down ? 503 : 200, b.length);
        x.getResponseBody().write(b);
        x.close();
    }

    @Override
    public void close() {
        http.stop(0);
    }
}
