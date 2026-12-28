package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import com.lazydevs.agents.eval.json.Json;
import tools.jackson.databind.JsonNode;

/** Calls a running test server the way a user of the REST API does. */
public record TestApi(int port, String token) {

    public static final String ADMIN = "test-admin-token-123456";
    public static final String SECRET = "sk-ant-api03-abcdefghijklmnopqrstuvwxyz0123";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    /** An admin of a tenant of its own, so tests in one class do not see each other's data. */
    public static TestApi tenant(int port, String name) throws Exception {
        return new TestApi(port, new TestApi(port, ADMIN).key(name, "ADMIN"));
    }

    public String key(String tenant, String role) throws Exception {
        return ok("POST", "/keys", "{\"tenant\":\"" + tenant + "\",\"name\":\"" + role.toLowerCase() + "\",\"role\":\"" + role + "\"}").path("key").asString();
    }

    public HttpResponse<String> call(String method, String path, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path)).header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(60)).header("Authorization", "Bearer " + token);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    public JsonNode ok(String method, String path, String body) throws Exception {
        var r = call(method, path, body);
        assertThat(r.statusCode()).as(method + " " + path + ": " + r.body()).isLessThan(300);
        return Json.parse(r.body());
    }

    public JsonNode get(String path) throws Exception {
        return ok("GET", path, null);
    }

    /** Runs an eval config and returns the finished experiment. */
    public JsonNode eval(String config) throws Exception {
        String job = ok("POST", "/runs", "{\"config\":\"" + config + "\"}").path("id").asString();
        for (int i = 0; i < 600; i++) {
            JsonNode j = get("/runs/" + job);
            if ("failed".equals(j.path("status").asString())) throw new AssertionError(j.toString());
            if ("done".equals(j.path("status").asString())) return get("/experiments/" + j.path("experimentId").asString());
            Thread.sleep(50);
        }
        throw new AssertionError("the eval did not finish");
    }

    /** Starts an agentic run and returns its state once it has finished. */
    public JsonNode agentRun(String agent, String body) throws Exception {
        return finished(ok("POST", "/agents/" + agent + "/runs", body).path("runId").asString());
    }

    /** The state of an agentic run once it has finished. */
    public JsonNode finished(String id) throws Exception {
        for (int i = 0; i < 600; i++) {
            JsonNode s = get("/agent-runs/" + id);
            if (s.hasNonNull("finishedAt")) return s;
            Thread.sleep(50);
        }
        throw new AssertionError("the run did not finish");
    }
}
