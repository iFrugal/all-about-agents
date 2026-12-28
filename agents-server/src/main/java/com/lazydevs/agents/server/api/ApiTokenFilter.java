package com.lazydevs.agents.server.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.lazydevs.agents.eval.json.Json;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Authenticates every API request with a bearer token (constant-time comparison), limits body size and sets
 * security headers. If no token is configured, a random one is generated at startup and printed once, so the
 * API is never open by accident. Per-tenant hashed API keys and single sign-on (IdentityProvider) also resolve
 * a principal; every handler then checks the role. A genuine sign-in without a role gets 403 with a sentence for the
 * person; every other credential that is not accepted gets 401.
 */
@Component
public class ApiTokenFilter extends OncePerRequestFilter {

    private final byte[] tokenHash;
    private final long maxBody;
    private final com.lazydevs.agents.server.tenancy.ApiKeyService keys;
    private final java.util.List<com.lazydevs.agents.server.tenancy.IdentityProvider> sso;
    private java.util.List<com.lazydevs.agents.server.tenancy.BearerIdentity> bearers = java.util.List.of();

    /** Bearer tokens that are not API keys, such as OIDC access tokens. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setBearers(java.util.List<com.lazydevs.agents.server.tenancy.BearerIdentity> bearers) {
        this.bearers = bearers;
    }

    public ApiTokenFilter(@Value("${agents.api.token:}") String token, @Value("${agents.api.max-body-bytes}") long maxBody,
                          com.lazydevs.agents.server.tenancy.ApiKeyService keys, java.util.List<com.lazydevs.agents.server.tenancy.IdentityProvider> sso) {
        this.sso = sso;
        String t = token;
        if (t == null || t.isBlank()) {
            byte[] b = new byte[24];
            new SecureRandom().nextBytes(b);
            t = "aag_" + HexFormat.of().formatHex(b);
            System.err.println("No AGENTS_API_TOKEN set. Generated an admin token for this process: " + t);
        }
        this.tokenHash = sha(t);
        this.maxBody = maxBody;
        this.keys = keys;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("Referrer-Policy", "no-referrer");
        if (req.getContentLengthLong() > maxBody) {
            res.sendError(413);
            return;
        }
        String auth = req.getHeader("Authorization");
        if (auth == null) {
            var viaSso = sso.stream().map(p -> p.authenticate(req)).flatMap(java.util.Optional::stream).findFirst();
            if (viaSso.isPresent()) {
                req.setAttribute(com.lazydevs.agents.server.tenancy.Principal.ATTRIBUTE, viaSso.get());
                chain.doFilter(req, res);
                return;
            }
        }
        if (auth == null || !auth.startsWith("Bearer ")) {
            res.setHeader("WWW-Authenticate", "Bearer");
            res.sendError(401);
            return;
        }
        String presented = auth.substring(7).strip();
        com.lazydevs.agents.server.tenancy.Principal principal;
        com.lazydevs.agents.server.tenancy.NoRoleException noRole = null;
        if (MessageDigest.isEqual(tokenHash, sha(presented))) {
            principal = com.lazydevs.agents.server.tenancy.Principal.ADMIN;
        } else {
            principal = keys.authenticate(presented).orElse(null);
            if (principal == null && !presented.startsWith("aag_")) {
                for (var bearer : bearers) {
                    try {
                        principal = bearer.authenticateBearer(presented).orElse(null);
                    } catch (com.lazydevs.agents.server.tenancy.NoRoleException e) {
                        noRole = e;
                    }
                    if (principal != null) break;
                }
            }
        }
        if (principal == null && noRole != null) {
            res.setStatus(403);
            res.setContentType("application/json;charset=UTF-8");
            res.getWriter().write(Json.write(Json.object().put("error", noRole.getMessage())));
            return;
        }
        if (principal == null) {
            res.sendError(401);
            return;
        }
        req.setAttribute(com.lazydevs.agents.server.tenancy.Principal.ATTRIBUTE, principal);
        chain.doFilter(req, res);
    }

    private static byte[] sha(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
