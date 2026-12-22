package com.lazydevs.agents.server.tenancy;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletRequest;

/** Who is calling: their tenant, their role and which key they used. Every query is scoped by the tenant. */
public record Principal(String tenant, Role role, String keyId, String name) {

    public static final String ATTRIBUTE = "agents.principal";
    public static final Principal ADMIN = new Principal("default", Role.ADMIN, "bootstrap", "bootstrap-admin");

    public static Principal of(HttpServletRequest req) {
        Object p = req.getAttribute(ATTRIBUTE);
        if (p instanceof Principal pr) {
            return pr;
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }

    public Principal require(Role needed) {
        if (!role.covers(needed)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "requires role " + needed);
        }
        return this;
    }

    public String actor() {
        return name + " (" + keyId + ")";
    }
}
