package com.lazydevs.agents.server.tenancy;

import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Turns a request into a principal. The API tries each provider in order: the bootstrap token, per-tenant API
 * keys, then single sign-on. An OIDC provider (validating JWTs against the issuer's keys) plugs in here.
 */
public interface IdentityProvider {
    Optional<Principal> authenticate(HttpServletRequest request);
}
