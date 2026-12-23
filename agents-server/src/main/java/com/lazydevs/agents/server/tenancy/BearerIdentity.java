package com.lazydevs.agents.server.tenancy;

import java.util.Optional;

/** Turns a bearer token that is not a platform API key (such as an OIDC access token) into a principal. */
public interface BearerIdentity {
    Optional<Principal> authenticateBearer(String token);
}
