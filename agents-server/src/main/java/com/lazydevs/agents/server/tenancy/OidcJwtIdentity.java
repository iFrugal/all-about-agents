package com.lazydevs.agents.server.tenancy;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.json.Json;
import tools.jackson.databind.JsonNode;

/**
 * Sign-in with any standard OpenID Connect provider (Entra ID, Okta, Google, Keycloak...): a bearer token that is a
 * JWT is checked against the issuer's published keys. Only asymmetric signatures are accepted (RS256/384/512,
 * ES256/384), the key must match the algorithm, and issuer, audience, expiry and not-before are enforced with a small
 * clock skew. Groups map to roles through agents.oidc.group-roles, as for proxy sign-on; anyone else is a VIEWER.
 * Off unless agents.oidc.issuer and agents.oidc.audience are set. Keys are found through the issuer's discovery
 * document unless agents.oidc.jwks-uri is given, and are fetched over HTTPS (plain HTTP only for a loopback issuer).
 */
@Component
public class OidcJwtIdentity implements BearerIdentity {

    private static final Logger log = LoggerFactory.getLogger(OidcJwtIdentity.class);
    private static final int MAX_TOKEN = 16 * 1024;
    private static final Duration KEYS_TTL = Duration.ofMinutes(10);
    private static final Duration REFRESH_GAP = Duration.ofMinutes(1);
    private static final Map<String, String> ALGS = Map.of(
            "RS256", "SHA256withRSA", "RS384", "SHA384withRSA", "RS512", "SHA512withRSA",
            "ES256", "SHA256withECDSAinP1363Format", "ES384", "SHA384withECDSAinP1363Format");
    private static final Map<String, String> CURVES = Map.of("ES256", "P-256", "ES384", "P-384");

    private final String issuer;
    private final String audience;
    private final String jwksUri;
    private final String userClaim;
    private final String groupsClaim;
    private final String tenantClaim;
    private final Duration skew;
    private final Map<String, Role> groupRoles = new LinkedHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final Clock clock;

    private volatile Map<String, Jwk> keys = Map.of();
    private volatile Instant fetchedAt = Instant.EPOCH;
    private volatile String resolvedJwksUri;

    record Jwk(String kid, String kty, String crv, String alg, PublicKey key) {}

    @Autowired
    public OidcJwtIdentity(@Value("${agents.oidc.issuer:}") String issuer, @Value("${agents.oidc.audience:}") String audience,
                           @Value("${agents.oidc.jwks-uri:}") String jwksUri,
                           @Value("${agents.oidc.user-claim:preferred_username}") String userClaim,
                           @Value("${agents.oidc.groups-claim:groups}") String groupsClaim,
                           @Value("${agents.oidc.tenant-claim:}") String tenantClaim,
                           @Value("${agents.oidc.group-roles:}") String groupRoles,
                           @Value("${agents.oidc.clock-skew:PT60S}") Duration skew) {
        this(issuer, audience, jwksUri, userClaim, groupsClaim, tenantClaim, groupRoles, skew, Clock.systemUTC());
    }

    OidcJwtIdentity(String issuer, String audience, String jwksUri, String userClaim, String groupsClaim, String tenantClaim,
                    String groupRoles, Duration skew, Clock clock) {
        this.issuer = issuer == null ? "" : issuer.strip();
        this.audience = audience == null ? "" : audience.strip();
        if (!this.issuer.isEmpty() && this.audience.isEmpty()) {
            throw new IllegalStateException("agents.oidc.audience is required when agents.oidc.issuer is set");
        }
        if (!this.issuer.isEmpty()) checkUrl(this.issuer, "agents.oidc.issuer");
        this.jwksUri = jwksUri == null || jwksUri.isBlank() ? null : checkUrl(jwksUri.strip(), "agents.oidc.jwks-uri");
        this.userClaim = userClaim;
        this.groupsClaim = groupsClaim;
        this.tenantClaim = tenantClaim == null || tenantClaim.isBlank() ? null : tenantClaim;
        this.skew = skew;
        this.clock = clock;
        for (String pair : groupRoles.split(",")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && !kv[0].isBlank()) this.groupRoles.put(kv[0].strip(), Role.valueOf(kv[1].strip().toUpperCase()));
        }
    }

    public boolean enabled() {
        return !issuer.isEmpty();
    }

    @Override
    public Optional<Principal> authenticateBearer(String token) {
        if (!enabled() || token == null || token.length() > MAX_TOKEN) return Optional.empty();
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3) return Optional.empty();
        try {
            JsonNode header = Json.parse(new String(b64(parts[0]), StandardCharsets.UTF_8));
            String alg = header.path("alg").asString("");
            if (!ALGS.containsKey(alg)) return reject("algorithm " + alg + " is not accepted");
            Jwk jwk = key(header.path("kid").asString(null), alg);
            if (jwk == null) return reject("no matching signing key");
            Signature sig = Signature.getInstance(ALGS.get(alg));
            sig.initVerify(jwk.key());
            sig.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!sig.verify(b64(parts[2]))) return reject("bad signature");
            JsonNode claims = Json.parse(new String(b64(parts[1]), StandardCharsets.UTF_8));
            Instant now = clock.instant();
            if (!issuer.equals(claims.path("iss").asString(""))) return reject("wrong issuer");
            if (!audienceMatches(claims.path("aud"))) return reject("wrong audience");
            if (!claims.path("exp").isNumber() || Instant.ofEpochSecond(claims.get("exp").asLong()).plus(skew).isBefore(now)) return reject("expired");
            if (claims.path("nbf").isNumber() && Instant.ofEpochSecond(claims.get("nbf").asLong()).minus(skew).isAfter(now)) return reject("not valid yet");
            String user = claims.path(userClaim).asString(null);
            if (user == null || user.isBlank()) user = claims.path("email").asString(null);
            if (user == null || user.isBlank()) user = claims.path("sub").asString(null);
            if (user == null || user.isBlank() || user.length() > 200) return reject("no user name");
            String tenant = tenantClaim == null ? "default"
                    : Optional.ofNullable(claims.path(tenantClaim).asString(null)).filter(t -> t.matches("[a-z0-9_-]{1,64}")).orElse(null);
            if (tenant == null) return reject("no valid tenant claim");
            Role role = Role.VIEWER;
            JsonNode groups = claims.path(groupsClaim);
            if (groups.isArray()) {
                for (JsonNode g : groups) {
                    Role r = groupRoles.get(g.asString(""));
                    if (r != null && r.covers(role)) role = r;
                }
            }
            return Optional.of(new Principal(tenant, role, "oidc", user.strip()));
        } catch (Exception e) {
            return reject("unreadable token");
        }
    }

    private static Optional<Principal> reject(String why) {
        log.debug("OIDC token refused: {}", why);
        return Optional.empty();
    }

    private boolean audienceMatches(JsonNode aud) {
        if (aud.isString()) return audience.equals(aud.asString());
        if (aud.isArray()) {
            for (JsonNode a : aud) if (audience.equals(a.asString(""))) return true;
        }
        return false;
    }

    /** The key for the token: by kid, else the only key that fits the algorithm. Unknown kids refresh the keys, at most once a minute. */
    private Jwk key(String kid, String alg) throws Exception {
        Instant now = clock.instant();
        if (keys.isEmpty() || fetchedAt.plus(KEYS_TTL).isBefore(now)) refresh();
        Jwk k = pick(kid, alg);
        if (k == null && kid != null && fetchedAt.plus(REFRESH_GAP).isBefore(now)) {
            refresh();
            k = pick(kid, alg);
        }
        return k;
    }

    private Jwk pick(String kid, String alg) {
        List<Jwk> fit = keys.values().stream().filter(k -> fits(k, alg)).toList();
        if (kid != null) return fit.stream().filter(k -> kid.equals(k.kid())).findFirst().orElse(null);
        return fit.size() == 1 ? fit.get(0) : null;
    }

    private static boolean fits(Jwk k, String alg) {
        if (k.alg() != null && !k.alg().equals(alg)) return false;
        if (alg.startsWith("RS")) return "RSA".equals(k.kty());
        return "EC".equals(k.kty()) && CURVES.get(alg).equals(k.crv());
    }

    private synchronized void refresh() throws Exception {
        String uri = jwksUri != null ? jwksUri : resolvedJwksUri;
        if (uri == null) {
            String base = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
            JsonNode discovery = get(base + "/.well-known/openid-configuration");
            if (!issuer.equals(discovery.path("issuer").asString(""))) throw new IllegalStateException("discovery document names another issuer");
            uri = checkUrl(discovery.path("jwks_uri").asString(""), "jwks_uri");
            resolvedJwksUri = uri;
        }
        Map<String, Jwk> out = new HashMap<>();
        int n = 0;
        for (JsonNode k : get(uri).path("keys")) {
            if (!"sig".equals(k.path("use").asString("sig"))) continue;
            PublicKey pk = publicKey(k);
            if (pk == null) continue;
            String kid = k.path("kid").asString(null);
            out.put(kid == null ? "#" + (n++) : kid, new Jwk(kid, k.path("kty").asString(), k.path("crv").asString(null), k.path("alg").asString(null), pk));
        }
        keys = Map.copyOf(out);
        fetchedAt = clock.instant();
    }

    static PublicKey publicKey(JsonNode k) throws Exception {
        switch (k.path("kty").asString("")) {
            case "RSA" -> {
                return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(
                        new BigInteger(1, b64(k.path("n").asString())), new BigInteger(1, b64(k.path("e").asString()))));
            }
            case "EC" -> {
                String curve = switch (k.path("crv").asString("")) {
                    case "P-256" -> "secp256r1";
                    case "P-384" -> "secp384r1";
                    default -> null;
                };
                if (curve == null) return null;
                AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
                params.init(new ECGenParameterSpec(curve));
                ECPoint point = new ECPoint(new BigInteger(1, b64(k.path("x").asString())), new BigInteger(1, b64(k.path("y").asString())));
                return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, params.getParameterSpec(ECParameterSpec.class)));
            }
            default -> {
                return null;
            }
        }
    }

    private JsonNode get(String uri) throws Exception {
        var res = http.send(HttpRequest.newBuilder(URI.create(uri)).timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200 || res.body().length() > 1_000_000) throw new IllegalStateException("could not read " + uri);
        return Json.parse(res.body());
    }

    private static byte[] b64(String s) {
        return Base64.getUrlDecoder().decode(s);
    }

    /** HTTPS, or plain HTTP to a loopback host (local test issuers). */
    static String checkUrl(String url, String what) {
        URI u = URI.create(url);
        boolean loopback = "localhost".equals(u.getHost()) || "127.0.0.1".equals(u.getHost()) || "[::1]".equals(u.getHost());
        if (!"https".equals(u.getScheme()) && !("http".equals(u.getScheme()) && loopback)) {
            throw new IllegalStateException(what + " must be an https URL");
        }
        return url;
    }
}
