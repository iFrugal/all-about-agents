package com.lazydevs.agents.eval.config;

import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

/**
 * The agent under test. {@code type} picks the adapter ("http", or a registered in-process target).
 * For HTTP: {@code request} is a JSON template where "{{input}}" and "{{input./path}}" are replaced with
 * case input, and {@code response} maps JSON pointers in the reply to trace fields.
 */
public record TargetSpec(String type, String url, String method, Map<String, String> headers, JsonNode request,
                         Map<String, String> response, String version, Integer timeoutSeconds, Integer retries,
                         List<String> allowedHosts, JsonNode options, Double rateLimitPerSecond) {
    public TargetSpec {
        headers = headers == null ? Map.of() : Map.copyOf(headers);
        response = response == null ? Map.of() : Map.copyOf(response);
        allowedHosts = allowedHosts == null ? List.of() : List.copyOf(allowedHosts);
    }

    public int timeoutOrDefault() {
        return timeoutSeconds == null ? 60 : timeoutSeconds;
    }

    public int retriesOrDefault() {
        return retries == null ? 1 : retries;
    }
}
