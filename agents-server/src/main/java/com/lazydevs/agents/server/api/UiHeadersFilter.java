package com.lazydevs.agents.server.api;

import java.io.IOException;

import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.lazydevs.agents.server.tenancy.BrowserSignIn;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Security headers for the web UI: a strict Content-Security-Policy (only our own script and styles, no inline
 * code, no third-party hosts, no framing), so even a bug that put trace text into the page as markup could not
 * run it or send data elsewhere. When people sign in from the browser, the page may also talk to the origins of the
 * identity provider, and to nothing else.
 */
@Component
public class UiHeadersFilter extends OncePerRequestFilter {

    private final String csp;

    public UiHeadersFilter(BrowserSignIn signIn) {
        String connect = String.join(" ", signIn.connectOrigins());
        this.csp = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'"
                + (connect.isEmpty() ? "" : " " + connect) + "; font-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        res.setHeader("Content-Security-Policy", csp);
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("Referrer-Policy", "no-referrer");
        res.setHeader("Cross-Origin-Opener-Policy", "same-origin");
        chain.doFilter(req, res);
    }
}
