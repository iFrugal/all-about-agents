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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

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
 * clock skew. Groups map to roles through agents.oidc.group-roles; a valid token that maps to no role is refused with
 * {@link NoRoleException}, because an account at the provider is not yet access to this server. Off unless
 * agents.oidc.issuer is set, which then needs agents.oidc.audience and agents.oidc.group-roles. Keys are found through
 * the issuer's discovery document unless agents.oidc.jwks-uri is given, and are fetched over HTTPS (plain HTTP only for
 * a loopback issuer), by one request at a time. While the issuer cannot be reached, the last keys stay in use for a day.
 */
@Component
public class OidcJwtIdentity implements BearerIdentity {

    private static final Logger log = LoggerFactory.getLogger(OidcJwtIdentity.class);
    private static final int MAX_TOKEN = 16 * 1024;
    private static final Duration KEYS_TTL = Duration.ofMinutes(10);
    /** How long keys are trusted when the issuer cannot be reached to confirm them. */
    private static final Duration KEYS_MAX_AGE = Duration.ofHours(24);
    /** The least time between two reads for a key id we do not know, so made-up ids cannot make us flood the issuer. */
    private static final Duration REFRESH_GAP = Duration.ofMinutes(1);
    private static final Duration RETRY_GAP = Duration.ofSeconds(10);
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
    private final Map<String, Role> groupRoles;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final Clock clock;

    private volatile Keys keys = new Keys(List.of(), Instant.EPOCH);
    /** One reader at a time. The two fields below are only touched while holding it. */
    private final ReentrantLock reading = new ReentrantLock();
    private Instant failedAt = Instant.EPOCH;
    private String resolvedJwksUri;

    record Jwk(String kid, String kty, String crv, String alg, PublicKey key) {}

    private record Keys(List<Jwk> all, Instant readAt) {
        boolean youngerThan(Duration age, Instant now) {
            return readAt.plus(age).isAfter(now);
        }
    }

    @Autowired
    public OidcJwtIdentity(@Value("${agents.oidc.issuer:}") String issuer, @Value("${agents.oidc.audience:}") String audience,
                           @Value("${agents.oidc.jwks-uri:}") String jwksUri,
                           @Value("${agents.oidc.user-claim:}") String userClaim,
                           @Value("${agents.oidc.groups-claim:}") String groupsClaim,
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
        // Blank counts as not set: that is what an environment variable passed through without a value looks like.
        this.userClaim = userClaim == null || userClaim.isBlank() ? "preferred_username" : userClaim.strip();
        this.groupsClaim = groupsClaim == null || groupsClaim.isBlank() ? "groups" : groupsClaim.strip();
        this.tenantClaim = tenantClaim == null || tenantClaim.isBlank() ? null : tenantClaim.strip();
        this.skew = skew == null ? Duration.ofSeconds(60) : skew;
        this.clock = clock;
        this.groupRoles = groupRoles(groupRoles);
        if (!this.issuer.isEmpty() && this.groupRoles.isEmpty()) {
            throw new IllegalStateException("agents.oidc.group-roles is required when agents.oidc.issuer is set, such as "
                    + "eval-admins=ADMIN,eval-qa=REVIEWER: without it nobody who signs in would have a role");
        }
    }

    /** "group=ROLE" pairs. A mistake stops the server, because skipping an entry would lock its people out in silence. */
    private static Map<String, Role> groupRoles(String text) {
        Map<String, Role> out = new LinkedHashMap<>();
        if (text == null || text.isBlank()) return out;
        for (String pair : text.split(",")) {
            int eq = pair.lastIndexOf('=');
            String group = eq < 0 ? "" : pair.substring(0, eq).strip();
            Role role = eq < 0 ? null : Arrays.stream(Role.values()).filter(r -> r.name().equalsIgnoreCase(pair.substring(eq + 1).strip())).findFirst().orElse(null);
            if (group.isEmpty() || role == null) {
                throw new IllegalStateException("agents.oidc.group-roles has the entry '" + pair.strip() + "', which is not group=ROLE with one of "
                        + Arrays.toString(Role.values()));
            }
            if (out.put(group, role) != null) throw new IllegalStateException("agents.oidc.group-roles names the group '" + group + "' twice");
        }
        return out;
    }

    public boolean enabled() {
        return !issuer.isEmpty();
    }

    @Override
    public Optional<Principal> authenticateBearer(String token) {
        if (!enabled() || token == null || token.length() > MAX_TOKEN) return Optional.empty();
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3) return Optional.empty();
        String tenant;
        String user;
        Role role;
        try {
            JsonNode header = Json.parse(new String(b64(parts[0]), StandardCharsets.UTF_8));
            String alg = header.path("alg").asString("");
            if (!ALGS.containsKey(alg)) return reject("algorithm " + alg + " is not accepted");
            // Extensions the sender marks as must-understand (RFC 7515, 4.1.11). We know none.
            if (header.has("crit")) return reject("critical header");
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
            user = claims.path(userClaim).asString(null);
            if (user == null || user.isBlank()) user = claims.path("email").asString(null);
            if (user == null || user.isBlank()) user = claims.path("sub").asString(null);
            if (user == null || user.isBlank() || user.length() > 200) return reject("no user name");
            tenant = tenantClaim == null ? "default"
                    : Optional.ofNullable(claims.path(tenantClaim).asString(null)).filter(t -> t.matches("[a-z0-9_-]{1,64}")).orElse(null);
            if (tenant == null) return reject("no valid tenant claim");
            role = role(claims.path(groupsClaim));
        } catch (Exception e) {
            return reject("unreadable token");
        }
        if (role == null) {
            log.debug("OIDC sign-in refused: no group of this account has a role");
            throw new NoRoleException();
        }
        return Optional.of(new Principal(tenant, role, "oidc", user.strip()));
    }

    /** The highest role of any group, or null. Some providers send a single group as a plain string. */
    private Role role(JsonNode groups) {
        Role best = null;
        for (JsonNode g : groups.isArray() ? groups : List.of(groups)) {
            Role r = g.isString() ? groupRoles.get(g.asString()) : null;
            if (r != null && (best == null || r.covers(best))) best = r;
        }
        return best;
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

    /**
     * The key for the token: by kid, else the only key that fits the algorithm. A token whose key we have never waits
     * for the issuer while someone else is asking it, and a failed read leaves the keys we have in use.
     */
    private Jwk key(String kid, String alg) {
        Keys seen = keys;
        Instant now = clock.instant();
        Jwk known = seen.youngerThan(KEYS_MAX_AGE, now) ? pick(seen, kid, alg) : null;
        if (known != null) {
            if (!seen.youngerThan(KEYS_TTL, now) && reading.tryLock()) {
                try {
                    refresh(seen);
                } finally {
                    reading.unlock();
                }
                return pick(keys, kid, alg);
            }
            return known;
        }
        boolean mayAsk = !seen.youngerThan(KEYS_TTL, now) || kid != null && !seen.youngerThan(REFRESH_GAP, now);
        if (!mayAsk) return null;
        reading.lock();
        try {
            refresh(seen);
        } finally {
            reading.unlock();
        }
        return keys.youngerThan(KEYS_MAX_AGE, clock.instant()) ? pick(keys, kid, alg) : null;
    }

    private static Jwk pick(Keys keys, String kid, String alg) {
        List<Jwk> fit = keys.all().stream().filter(k -> fits(k, alg)).toList();
        if (kid != null) return fit.stream().filter(k -> kid.equals(k.kid())).findFirst().orElse(null);
        return fit.size() == 1 ? fit.get(0) : null;
    }

    private static boolean fits(Jwk k, String alg) {
        if (k.alg() != null && !k.alg().equals(alg)) return false;
        if (alg.startsWith("RS")) return "RSA".equals(k.kty());
        return "EC".equals(k.kty()) && CURVES.get(alg).equals(k.crv());
    }

    /** Reads the keys again, unless that happened since the caller looked, or just failed. Call it holding the lock. */
    private void refresh(Keys seen) {
        if (keys != seen || failedAt.plus(RETRY_GAP).isAfter(clock.instant())) return;
        try {
            List<Jwk> read = readKeys();
            if (read.isEmpty()) throw new IllegalStateException("the issuer published no key that can be used");
            keys = new Keys(read, clock.instant());
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            failedAt = clock.instant();
            // The issuer may have moved its keys, so look the address up again next time.
            resolvedJwksUri = null;
            log.warn("Could not read the signing keys of {}: {}", issuer, e.toString());
        }
    }

    private List<Jwk> readKeys() throws Exception {
        String uri = jwksUri != null ? jwksUri : resolvedJwksUri;
        if (uri == null) {
            String base = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
            JsonNode discovery = get(base + "/.well-known/openid-configuration");
            if (!issuer.equals(discovery.path("issuer").asString(""))) throw new IllegalStateException("discovery document names another issuer");
            uri = checkUrl(discovery.path("jwks_uri").asString(""), "jwks_uri");
            resolvedJwksUri = uri;
        }
        List<Jwk> out = new ArrayList<>();
        for (JsonNode k : get(uri).path("keys")) {
            if (!"sig".equals(k.path("use").asString("sig"))) continue;
            try {
                PublicKey pk = publicKey(k);
                if (pk != null) {
                    out.add(new Jwk(k.path("kid").asString(null), k.path("kty").asString(), k.path("crv").asString(null), k.path("alg").asString(null), pk));
                }
            } catch (Exception e) {
                log.warn("Skipped a signing key of {} that could not be read", issuer);
            }
        }
        return List.copyOf(out);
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
