package com.lazydevs.agents.server.tenancy;

import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * What the web UI needs to sign people in with the OpenID Connect provider that {@link OidcJwtIdentity} trusts: an
 * authorization code flow with PKCE that runs in the browser as a public client, so there is no client secret. All of
 * it is public. Off unless agents.oidc.client-id is set; the API then still accepts the provider's tokens.
 */
@Component
public class BrowserSignIn {

    /** Safe to put into a Content-Security-Policy as it is: nothing here can end a directive or add a source. */
    private static final String ORIGIN = "https://[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?(:\\d{1,5})?|http://(localhost|127\\.0\\.0\\.1)(:\\d{1,5})?";

    public record Settings(String issuer, String clientId, String scopes, String providerName) {}

    private final Settings settings;
    private final List<String> connectOrigins;

    public BrowserSignIn(@Value("${agents.oidc.issuer:}") String issuer, @Value("${agents.oidc.client-id:}") String clientId,
                         @Value("${agents.oidc.scopes:}") String scopes, @Value("${agents.oidc.provider-name:}") String providerName,
                         @Value("${agents.oidc.connect-origins:}") String connectOrigins) {
        Set<String> origins = new LinkedHashSet<>();
        for (String o : Arrays.stream(connectOrigins.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList()) {
            origins.add(origin(o, "agents.oidc.connect-origins"));
        }
        if (clientId.isBlank()) {
            this.settings = null;
            this.connectOrigins = List.of();
            return;
        }
        if (issuer.isBlank()) throw new IllegalStateException("agents.oidc.issuer is required when agents.oidc.client-id is set");
        String wanted = or(scopes, "openid profile offline_access");
        if (!Arrays.asList(wanted.split("\\s+")).contains("openid")) throw new IllegalStateException("agents.oidc.scopes must include openid");
        this.settings = new Settings(issuer.strip(), clientId.strip(), wanted, or(providerName, "single sign-on"));
        URI i = URI.create(issuer.strip());
        Set<String> all = new LinkedHashSet<>();
        all.add(origin(i.getScheme() + "://" + i.getRawAuthority(), "agents.oidc.issuer"));
        all.addAll(origins);
        this.connectOrigins = List.copyOf(all);
    }

    /** Empty when people cannot sign in from the browser. */
    public Optional<Settings> settings() {
        return Optional.ofNullable(settings);
    }

    /** The only other origins the UI may talk to: the issuer, and hosts its endpoints live on. */
    public List<String> connectOrigins() {
        return connectOrigins;
    }

    private static String or(String value, String fallback) {
        return value.isBlank() ? fallback : value.strip();
    }

    private static String origin(String value, String what) {
        if (!value.matches(ORIGIN)) {
            throw new IllegalStateException(what + " must be an https origin such as https://login.example.com, or http on localhost or 127.0.0.1, not " + value);
        }
        return value;
    }
}
