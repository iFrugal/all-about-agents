package com.lazydevs.agents.server.tenancy;

/** The token is genuine, but the person it names has no role here. Answered with 403, not 401: signing in again would not help. */
public class NoRoleException extends RuntimeException {

    public NoRoleException() {
        super("You are signed in, but this account has no role here. Ask an admin to give it one.", null, false, false);
    }
}
