package com.lazydevs.agents.server.tenancy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Single sign-on through an authenticating reverse proxy (oauth2-proxy, an ingress with OIDC, Azure App Proxy):
 * the proxy signs the user in with the company identity provider and forwards the user, their groups and
 * tenant in headers. Those headers are trusted only when the request also carries the shared proxy secret,
 * compared in constant time, so a client that reaches the server directly cannot forge them. Groups map to
 * roles through agents.sso.group-roles ("eval-admins=ADMIN,eval-qa=REVIEWER"); a user with no mapped group is
 * a VIEWER. Off unless agents.sso.proxy-secret is set.
 */
@Component
public class ProxySsoIdentity implements IdentityProvider {

    public static final String SECRET_HEADER = "X-Agents-Proxy-Secret";

    private final byte[] secret;
    private final String userHeader;
    private final String groupsHeader;
    private final String tenantHeader;
    private final Map<String, Role> groupRoles = new LinkedHashMap<>();

    public ProxySsoIdentity(@Value("${agents.sso.proxy-secret:}") String secret,
                            @Value("${agents.sso.user-header:X-Forwarded-User}") String userHeader,
                            @Value("${agents.sso.groups-header:X-Forwarded-Groups}") String groupsHeader,
                            @Value("${agents.sso.tenant-header:X-Forwarded-Tenant}") String tenantHeader,
                            @Value("${agents.sso.group-roles:}") String groupRoles) {
        if (!secret.isBlank() && secret.length() < 24) {
            throw new IllegalStateException("agents.sso.proxy-secret must be at least 24 characters");
        }
        this.secret = secret.isBlank() ? null : secret.getBytes(StandardCharsets.UTF_8);
        this.userHeader = userHeader;
        this.groupsHeader = groupsHeader;
        this.tenantHeader = tenantHeader;
        for (String pair : groupRoles.split(",")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && !kv[0].isBlank()) {
                this.groupRoles.put(kv[0].strip(), Role.valueOf(kv[1].strip().toUpperCase()));
            }
        }
    }

    @Override
    public Optional<Principal> authenticate(HttpServletRequest req) {
        String presented = req.getHeader(SECRET_HEADER);
        if (secret == null || presented == null
                || !MessageDigest.isEqual(secret, presented.getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }
        String user = req.getHeader(userHeader);
        if (user == null || user.isBlank() || user.length() > 200) {
            return Optional.empty();
        }
        String tenant = Optional.ofNullable(req.getHeader(tenantHeader)).filter(t -> t.matches("[a-z0-9_-]{1,64}")).orElse("default");
        Role role = Role.VIEWER;
        String groups = req.getHeader(groupsHeader);
        if (groups != null) {
            for (String g : Arrays.stream(groups.split(",")).map(String::strip).toList()) {
                Role r = groupRoles.get(g);
                if (r != null && r.covers(role)) {
                    role = r;
                }
            }
        }
        return Optional.of(new Principal(tenant, role, "sso", user.strip()));
    }
}
