package com.lazydevs.agents.server.tenancy;

import java.util.Optional;

/** Turns a bearer token that is not a platform API key (such as an OIDC access token) into a principal. */
public interface BearerIdentity {

    /**
     * The caller, or empty when the token is not accepted.
     *
     * @throws NoRoleException when the token is valid but its owner has no role here
     */
    Optional<Principal> authenticateBearer(String token);
}
