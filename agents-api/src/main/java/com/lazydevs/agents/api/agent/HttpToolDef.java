package com.lazydevs.agents.api.agent;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.EgressGuard;
import com.lazydevs.agents.eval.security.SideEffect;
import com.lazydevs.agents.eval.security.Tool;
import com.lazydevs.agents.eval.security.ToolPolicy;
import tools.jackson.databind.JsonNode;

/**
 * A tool configured from the UI as an HTTP contract: method, URL template, argument schema and the hosts it may
 * reach. Arguments fill "{{name}}" placeholders URL-encoded, so a model cannot change the host or path shape.
 * The egress guard checks every request (allowlisted hosts only, HTTPS, no private or metadata addresses), no
 * redirects are followed, and responses are capped at 1 MB. Results are untrusted unless marked otherwise.
 * Header values come from what {@code headersFromEnv} names, never from the definition: an environment variable, or
 * {@code secret://name} for a secret in the platform's vault.
 */
public record HttpToolDef(String name, String description, SideEffect sideEffect, JsonNode args, String method, String url,
                          Boolean sendArgsAsBody, List<String> allowedHosts, Boolean requiresApproval, Set<String> scopes,
                          Integer maxCalls, Boolean resultTrusted, Map<String, String> headersFromEnv) {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(\\w+)}}");
    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10)).build();

    public HttpToolDef {
        args = Json.orNull(args);
    }

    public void validate() {
        if (name == null || !name.matches("[a-z][a-z0-9_]{1,40}")) throw new IllegalArgumentException("tool name must be lowercase snake_case");
        if (url == null || !url.startsWith("https://")) throw new IllegalArgumentException("tool " + name + ": url must be https");
        if (allowedHosts == null || allowedHosts.isEmpty()) throw new IllegalArgumentException("tool " + name + ": allowedHosts is required");
        String host = URI.create(PLACEHOLDER.matcher(url).replaceAll("x")).getHost();
        if (host == null || !allowedHosts.contains(host)) throw new IllegalArgumentException("tool " + name + ": the url host must be in allowedHosts");
        if (url.substring(8).split("/", 2)[0].contains("{{")) throw new IllegalArgumentException("tool " + name + ": placeholders cannot be in the host");
        if (headersFromEnv != null) {
            headersFromEnv.forEach((h, ref) -> {
                if (ref == null || !(ref.matches("[A-Za-z_][A-Za-z0-9_]{0,100}") || ref.matches("secret://[a-z][a-z0-9_-]{1,60}"))) {
                    throw new IllegalArgumentException("tool " + name + ": header " + h + " must name an environment variable or secret://name");
                }
            });
        }
    }

    public ToolPolicy policy() {
        SideEffect se = sideEffect == null ? SideEffect.READ : sideEffect;
        return new ToolPolicy(name, description, se, args, Boolean.TRUE.equals(resultTrusted),
                Boolean.TRUE.equals(requiresApproval) || se.atLeast(SideEffect.IRREVERSIBLE), maxCalls == null ? 10 : maxCalls, scopes);
    }

    /** This contract as a {@link Tool}, with header values from the environment. */
    public Tool toTool() {
        return toTool(System::getenv);
    }

    /** @param resolve the value of a header reference (an environment variable name or secret://name), or null */
    public Tool toTool(Function<String, String> resolve) {
        return Tool.of(policy(), impl(resolve));
    }

    public Function<JsonNode, JsonNode> impl() {
        return impl(System::getenv);
    }

    public Function<JsonNode, JsonNode> impl(Function<String, String> resolve) {
        EgressGuard egress = new EgressGuard(allowedHosts, false, true);
        return a -> {
            Matcher m = PLACEHOLDER.matcher(url);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                m.appendReplacement(sb, Matcher.quoteReplacement(URLEncoder.encode(a.path(m.group(1)).asString(""), StandardCharsets.UTF_8)));
            }
            m.appendTail(sb);
            URI uri = URI.create(sb.toString());
            var check = egress.check(uri);
            if (!check.allowed()) {
                throw new IllegalStateException("egress blocked: " + check.reason());
            }
            String verb = method == null ? "GET" : method.toUpperCase();
            var b = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).header("Accept", "application/json");
            if (headersFromEnv != null) {
                headersFromEnv.forEach((h, env) -> {
                    String v = resolve.apply(env);
                    if (v != null) b.header(h, v);
                });
            }
            if (Boolean.TRUE.equals(sendArgsAsBody)) {
                b.header("Content-Type", "application/json").method(verb, HttpRequest.BodyPublishers.ofString(Json.write(a)));
            } else {
                b.method(verb, HttpRequest.BodyPublishers.noBody());
            }
            try {
                HttpResponse<java.io.InputStream> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
                byte[] body;
                try (var in = r.body()) {
                    body = in.readNBytes(1_000_000);
                }
                String text = new String(body, StandardCharsets.UTF_8);
                var out = Json.object().put("status", r.statusCode());
                try {
                    out.set("body", Json.parse(text));
                } catch (RuntimeException e) {
                    out.put("body", text);
                }
                return out;
            } catch (java.io.IOException e) {
                throw new IllegalStateException("request failed: " + e.getClass().getSimpleName());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted");
            }
        };
    }
}
