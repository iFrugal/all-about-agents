package com.lazydevs.agents.server.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.lazydevs.agents.server.TestIssuer;
import tools.jackson.databind.node.ObjectNode;

/** How the issuer's signing keys are read, kept and renewed, and which settings stop the server. */
class OidcKeysTest {

    static final class TestClock extends Clock {
        volatile Instant now = Instant.now();

        void pass(Duration d) {
            now = now.plus(d);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    final TestClock clock = new TestClock();
    TestIssuer issuer;
    OidcJwtIdentity identity;

    @BeforeEach
    void start() throws Exception {
        issuer = new TestIssuer();
        identity = identity(issuer.issuer, TestIssuer.AUDIENCE, "admins=ADMIN");
    }

    @AfterEach
    void stop() {
        issuer.close();
    }

    OidcJwtIdentity identity(String iss, String audience, String groupRoles) {
        return new OidcJwtIdentity(iss, audience, "", "", "", "", groupRoles, null, clock);
    }

    /** Signs in with a token that is current on the test's clock. */
    Optional<Principal> signIn(String kid) throws Exception {
        ObjectNode claims = issuer.claims("ada", "admins").put("exp", clock.now.plus(Duration.ofMinutes(5)).getEpochSecond());
        return identity.authenticateBearer(TestIssuer.sign("RS256", kid, issuer.rsa.getPrivate(), claims));
    }

    List<Optional<Principal>> signInTogether(int people, String kid) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Optional<Principal>>> calls = new ArrayList<>();
            for (int i = 0; i < people; i++) calls.add(pool.submit(() -> signIn(kid)));
            List<Optional<Principal>> out = new ArrayList<>();
            for (var c : calls) out.add(c.get());
            return out;
        }
    }

    @Test
    void requestsThatArriveTogetherReadTheKeysOnce() throws Exception {
        issuer.delayMs = 200;
        assertThat(signInTogether(30, "rsa-1")).allMatch(Optional::isPresent);
        assertThat(issuer.reads.get()).isEqualTo(1);
        clock.pass(Duration.ofMinutes(11));
        assertThat(signInTogether(30, "rsa-1")).allMatch(Optional::isPresent);
        assertThat(issuer.reads.get()).isEqualTo(2);
    }

    @Test
    void anIssuerThatIsDownIsNotAskedOnEveryRequest() throws Exception {
        issuer.down = true;
        assertThat(signInTogether(20, "rsa-1")).allMatch(Optional::isEmpty);
        assertThat(issuer.discoveries.get()).isEqualTo(1);
        issuer.down = false;
        assertThat(signIn("rsa-1")).as("asked again only after a pause").isEmpty();
        assertThat(issuer.discoveries.get()).isEqualTo(1);
        clock.pass(Duration.ofSeconds(11));
        assertThat(signIn("rsa-1")).isPresent();
    }

    @Test
    void theLastKeysStayInUseWhileTheIssuerIsDownButNotForever() throws Exception {
        assertThat(signIn("rsa-1")).isPresent();
        issuer.down = true;
        clock.pass(Duration.ofMinutes(11));
        assertThat(signInTogether(20, "rsa-1")).allMatch(Optional::isPresent);
        assertThat(issuer.reads.get()).as("one try, not one per request").isEqualTo(2);
        clock.pass(Duration.ofHours(24));
        assertThat(signIn("rsa-1")).isEmpty();
        issuer.down = false;
        clock.pass(Duration.ofSeconds(11));
        assertThat(signIn("rsa-1")).isPresent();
    }

    @Test
    void anEmptyKeySetDoesNotReplaceGoodKeysAndOneBadKeyDoesNotSpoilTheRest() throws Exception {
        issuer.brokenKeyFirst = true;
        assertThat(signIn("rsa-1")).isPresent();
        issuer.noKeys = true;
        clock.pass(Duration.ofMinutes(11));
        assertThat(signIn("rsa-1")).isPresent();
    }

    @Test
    void aNewKeyIsPickedUpAndMadeUpKeyIdsDoNotFloodTheIssuer() throws Exception {
        assertThat(signIn("rsa-1")).isPresent();
        for (int i = 0; i < 10; i++) assertThat(signIn("made-up-" + i)).isEmpty();
        assertThat(issuer.reads.get()).isEqualTo(1);
        issuer.rsaKid = "rsa-2";
        clock.pass(Duration.ofMinutes(2));
        assertThat(signInTogether(20, "rsa-2")).allMatch(Optional::isPresent);
        assertThat(issuer.reads.get()).isEqualTo(2);
        assertThat(signIn("rsa-1")).as("a key the issuer withdrew").isEmpty();
    }

    @Test
    void settingsThatWouldLockPeopleOutStopTheServer() {
        String iss = issuer.issuer;
        assertThatThrownBy(() -> identity(iss, TestIssuer.AUDIENCE, " ")).hasMessageContaining("agents.oidc.group-roles is required");
        assertThatThrownBy(() -> identity(iss, "", "a=ADMIN")).hasMessageContaining("agents.oidc.audience is required");
        assertThatThrownBy(() -> identity("http://login.example.com", TestIssuer.AUDIENCE, "a=ADMIN")).hasMessageContaining("must be an https URL");
        for (String bad : List.of("admins", "=ADMIN", "a=ADMIN,,b=VIEWER", "a=ADMIN,b", "a=BOSS", "a=", "a=ADMIN,a=VIEWER")) {
            assertThatThrownBy(() -> identity(iss, TestIssuer.AUDIENCE, bad)).as(bad).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("agents.oidc.group-roles");
        }
        identity(iss, TestIssuer.AUDIENCE, " a = admin , CN=qa=REVIEWER");
    }

    @Test
    void browserSignInTakesOnlyPlainOrigins() {
        var off = new BrowserSignIn("https://login.example.com/x", "", "", "", "https://t.example.com");
        assertThat(off.settings()).isEmpty();
        assertThat(off.connectOrigins()).isEmpty();
        var on = new BrowserSignIn("https://login.example.com/x/v2.0", "id", " ", "", "https://t.example.com:8443, http://localhost:9000,https://login.example.com");
        assertThat(on.settings()).contains(new BrowserSignIn.Settings("https://login.example.com/x/v2.0", "id", "openid profile offline_access", "single sign-on"));
        assertThat(on.connectOrigins()).containsExactly("https://login.example.com", "https://t.example.com:8443", "http://localhost:9000");
        assertThatThrownBy(() -> new BrowserSignIn("", "id", "", "", "")).hasMessageContaining("agents.oidc.issuer is required");
        assertThatThrownBy(() -> new BrowserSignIn("https://a.example.com", "id", "profile", "", "")).hasMessageContaining("must include openid");
        assertThatThrownBy(() -> new BrowserSignIn("https://user@a.example.com", "id", "", "", "")).hasMessageContaining("agents.oidc.issuer");
        for (String bad : List.of("*", "https://*.example.com", "https://a.example.com/path", "http://a.example.com", "https:", "https://a.example.com; script-src *",
                "https://a.example.com 'unsafe-inline'", "'unsafe-eval'", "https://a.example.com\nX-Evil: 1", "data:", "http://localhost.evil.com")) {
            assertThatThrownBy(() -> new BrowserSignIn("https://a.example.com", "id", "", "", bad)).as(bad).hasMessageContaining("agents.oidc.connect-origins");
        }
    }
}
