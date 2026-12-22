package com.lazydevs.agents.eval.security;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;

/**
 * Outbound HTTP allowlist (OWASP ASI02 tool misuse, SSRF, exfiltration).
 *
 * <p>Only listed hosts are reachable ("api.example.com" or "*.example.com"). HTTPS is required unless the
 * host is explicitly listed as local for testing. Credentials in URLs are refused, and literal or resolved
 * private, loopback and link-local addresses (cloud metadata endpoints) are blocked unless allowed.
 */
public final class EgressGuard {

    private final List<String> allowedHosts;
    private final boolean allowPrivateNetworks;
    private final boolean resolveDns;

    public EgressGuard(List<String> allowedHosts, boolean allowPrivateNetworks, boolean resolveDns) {
        this.allowedHosts = allowedHosts.stream().map(h -> h.toLowerCase(Locale.ROOT)).toList();
        this.allowPrivateNetworks = allowPrivateNetworks;
        this.resolveDns = resolveDns;
    }

    public record Check(boolean allowed, String reason) {}

    public Check check(URI uri) {
        if (uri == null || uri.getHost() == null) {
            return new Check(false, "URL has no host");
        }
        String scheme = String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (uri.getRawUserInfo() != null) {
            return new Check(false, "credentials in URL are not allowed");
        }
        if (!hostAllowed(host)) {
            return new Check(false, "host '" + host + "' is not on the egress allowlist");
        }
        boolean local = host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1");
        if (!scheme.equals("https") && !(scheme.equals("http") && local && allowPrivateNetworks)) {
            return new Check(false, "only https is allowed (got " + scheme + ")");
        }
        if (!allowPrivateNetworks) {
            String blocked = privateAddress(host);
            if (blocked != null) {
                return new Check(false, blocked);
            }
        }
        return new Check(true, "allowed");
    }

    private boolean hostAllowed(String host) {
        for (String a : allowedHosts) {
            if (a.equals(host) || (a.startsWith("*.") && host.endsWith(a.substring(1)))) {
                return true;
            }
        }
        return false;
    }

    private String privateAddress(String host) {
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".internal")) {
            return "host '" + host + "' is a local name";
        }
        boolean literal = host.matches("[0-9.]+") || host.contains(":");
        if (!literal && !resolveDns) {
            return null;
        }
        try {
            for (InetAddress a : InetAddress.getAllByName(host)) {
                if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()
                        || a.isAnyLocalAddress() || a.isMulticastAddress() || isUniqueLocalV6(a)
                        || isCarrierGradeNat(a)) {
                    return "host '" + host + "' resolves to a private address " + a.getHostAddress();
                }
            }
        } catch (UnknownHostException e) {
            return "host '" + host + "' does not resolve";
        }
        return null;
    }

    private static boolean isUniqueLocalV6(InetAddress a) {
        byte[] b = a.getAddress();
        return b.length == 16 && (b[0] & 0xfe) == 0xfc;
    }

    private static boolean isCarrierGradeNat(InetAddress a) {
        byte[] b = a.getAddress();
        return b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64;
    }
}
