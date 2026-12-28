package com.lazydevs.agents.eval.target;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.lazydevs.agents.eval.config.TargetSpec;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.ToolCall;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.security.EgressGuard;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Calls an agent over HTTP.
 *
 * <p>Request: the {@code request} template is copied and every string "{{input}}" is replaced by the case
 * input, "{{input./path}}" by the value at that pointer, "{{case.id}}" and "{{trial}}" by those values.
 * With no template the case input is posted as is.
 *
 * <p>Response mapping keys (JSON pointers): output, toolCalls, endState, model, modelFingerprint,
 * inputTokens, outputTokens, costUsd. Tool calls are read as objects with name and arguments (or args).
 */
public final class HttpTarget implements Target {

    private static final Pattern PLACEHOLDER = Pattern.compile("^\\{\\{\\s*(input|case\\.id|trial)(\\.(/[^}]*))?\\s*}}$");
    private static final int MAX_RESPONSE_BYTES = 10 * 1024 * 1024;

    private final TargetSpec spec;
    private final HttpClient client;
    private final URI uri;

    public static final TargetFactory FACTORY = new TargetFactory() {
        @Override public String type() { return "http"; }
        @Override public Target create(TargetSpec spec, TargetContext ctx) { return new HttpTarget(spec); }
    };

    public HttpTarget(TargetSpec spec) {
        this.spec = spec;
        if (spec.url() == null) {
            throw new IllegalArgumentException("http target needs a url");
        }
        this.uri = URI.create(spec.url());
        List<String> hosts = spec.allowedHosts().isEmpty() ? List.of(uri.getHost()) : spec.allowedHosts();
        EgressGuard.Check c = new EgressGuard(hosts, true, false).check(uri);
        if (!c.allowed()) {
            throw new IllegalArgumentException("target url refused: " + c.reason());
        }
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public String version() {
        return spec.version() == null ? "unversioned" : spec.version();
    }

    @Override
    public TargetResponse invoke(EvalCase c, int trial) throws Exception {
        JsonNode body = spec.request() == null ? c.input() : render(spec.request(), c, trial);
        HttpRequest.Builder rb = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(spec.timeoutOrDefault()))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
        for (Map.Entry<String, String> h : spec.headers().entrySet()) {
            rb.header(h.getKey(), h.getValue());
        }
        String method = spec.method() == null ? "POST" : spec.method().toUpperCase();
        rb.method(method, HttpRequest.BodyPublishers.ofString(Json.write(body)));
        HttpResponse<byte[]> resp = client.send(rb.build(), HttpResponse.BodyHandlers.ofByteArray());
        if (resp.body().length > MAX_RESPONSE_BYTES) {
            throw new IllegalStateException("response larger than " + MAX_RESPONSE_BYTES + " bytes");
        }
        String text = new String(resp.body(), java.nio.charset.StandardCharsets.UTF_8);
        if (resp.statusCode() >= 400) {
            throw new IllegalStateException("HTTP " + resp.statusCode() + ": " + Json.abbreviate(text));
        }
        return map(Json.parseLenient(text));
    }

    TargetResponse map(JsonNode reply) {
        Map<String, String> m = spec.response();
        JsonNode output = m.containsKey("output") ? Json.at(reply, m.get("output")) : reply;
        List<ToolCall> calls = new ArrayList<>();
        if (m.containsKey("toolCalls")) {
            for (JsonNode tc : Json.at(reply, m.get("toolCalls"))) {
                JsonNode args = tc.has("arguments") ? tc.get("arguments") : tc.path("args");
                if (args.isString()) {
                    args = Json.parseLenient(args.stringValue());
                }
                calls.add(new ToolCall(tc.path("name").asString(""), args, tc.get("result"),
                        tc.path("decision").asString(ToolCall.ALLOWED), tc.path("error").asString(null)));
            }
        }
        JsonNode endState = m.containsKey("endState") ? Json.at(reply, m.get("endState")) : null;
        ModelInfo model = new ModelInfo(spec.options() == null ? null : spec.options().path("model").asString(null),
                text(reply, m.get("model")), text(reply, m.get("modelFingerprint")));
        // An agent that does not report its cost may well have one.
        boolean costKnown = m.containsKey("costUsd") && Json.at(reply, m.get("costUsd")).isNumber();
        Usage usage = new Usage((long) num(reply, m.get("inputTokens")), (long) num(reply, m.get("outputTokens")),
                num(reply, m.get("costUsd")), !costKnown);
        return new TargetResponse(output.isMissingNode() ? null : output, calls,
                endState == null || endState.isMissingNode() ? null : endState, model, usage, List.of(), List.of());
    }

    static JsonNode render(JsonNode template, EvalCase c, int trial) {
        if (template.isString()) {
            Matcher mm = PLACEHOLDER.matcher(template.stringValue());
            if (mm.matches()) {
                return switch (mm.group(1)) {
                    case "input" -> mm.group(3) == null ? c.input() : Json.at(c.input(), mm.group(3));
                    case "case.id" -> Json.text(c.id());
                    default -> Json.tree(trial);
                };
            }
            return template;
        }
        if (template.isObject()) {
            ObjectNode out = Json.object();
            for (Map.Entry<String, JsonNode> e : template.properties()) {
                out.set(e.getKey(), render(e.getValue(), c, trial));
            }
            return out;
        }
        if (template.isArray()) {
            ArrayNode out = Json.array();
            template.forEach(n -> out.add(render(n, c, trial)));
            return out;
        }
        return template;
    }

    private static String text(JsonNode reply, String pointer) {
        if (pointer == null) {
            return null;
        }
        JsonNode n = Json.at(reply, pointer);
        return n.isMissingNode() || n.isNull() ? null : n.asString();
    }

    private static double num(JsonNode reply, String pointer) {
        if (pointer == null) {
            return 0;
        }
        JsonNode n = Json.at(reply, pointer);
        return n.isNumber() ? n.doubleValue() : 0;
    }
}
