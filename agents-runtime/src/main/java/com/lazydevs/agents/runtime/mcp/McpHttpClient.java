package com.lazydevs.agents.runtime.mcp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.EgressGuard;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A client for one remote MCP server over Streamable HTTP: initialize, list tools, call a tool.
 *
 * <p>Every request passes the egress guard (allowlisted host, HTTPS, no private or metadata addresses unless allowed),
 * redirects are never followed, and replies are capped in size. Header values are given by the caller (resolved from
 * secrets or the environment), never logged. A session the server forgets (404) is started again once.
 */
public final class McpHttpClient {

    public static final String PROTOCOL_VERSION = "2025-11-25";
    static final int MAX_BYTES = 2_000_000;

    /** A tool as the server describes it. All of it is untrusted text from the server. */
    public record RemoteTool(String name, String description, JsonNode inputSchema, JsonNode annotations) {}

    public static final class McpException extends RuntimeException {
        public McpException(String message) {
            super(message);
        }
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10)).build();

    private final URI endpoint;
    private final Map<String, String> headers;
    private final EgressGuard egress;
    private final Duration timeout;
    private final AtomicLong ids = new AtomicLong();
    private volatile String session;
    private volatile String version;

    public McpHttpClient(URI endpoint, Map<String, String> headers, EgressGuard egress, Duration timeout) {
        this.endpoint = endpoint;
        this.headers = Map.copyOf(headers);
        this.egress = egress;
        this.timeout = timeout;
    }

    /** Every tool the server lists, following pagination (at most 50 pages). */
    public List<RemoteTool> listTools() {
        List<RemoteTool> out = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 50; page++) {
            ObjectNode params = Json.object();
            if (cursor != null) params.put("cursor", cursor);
            JsonNode r = request("tools/list", params);
            for (JsonNode t : r.path("tools")) {
                out.add(new RemoteTool(t.path("name").asString(""), t.path("description").asString(""),
                        t.has("inputSchema") ? t.get("inputSchema") : Json.object().put("type", "object"), t.get("annotations")));
            }
            cursor = r.path("nextCursor").asString(null);
            if (cursor == null || cursor.isEmpty()) return out;
        }
        throw new McpException("the server returned more than 50 pages of tools");
    }

    /** The tools/call result: content, optional structuredContent and isError. */
    public JsonNode callTool(String name, JsonNode args) {
        ObjectNode params = Json.object().put("name", name);
        params.set("arguments", args == null ? Json.object() : args);
        return request("tools/call", params);
    }

    private JsonNode request(String method, ObjectNode params) {
        if (session == null && version == null) initialize();
        try {
            return rpc(method, params);
        } catch (SessionGone e) {
            session = null;
            version = null;
            initialize();
            return rpc(method, params);
        }
    }

    private synchronized void initialize() {
        if (version != null) return;
        ObjectNode params = Json.object().put("protocolVersion", PROTOCOL_VERSION);
        params.putObject("capabilities");
        params.putObject("clientInfo").put("name", "all-about-agents").put("version", "1");
        JsonNode r = rpc("initialize", params);
        version = r.path("protocolVersion").asString(PROTOCOL_VERSION);
        notify("notifications/initialized");
    }

    private static final class SessionGone extends RuntimeException {}

    private HttpRequest.Builder base(String body) {
        var check = egress.check(endpoint);
        if (!check.allowed()) throw new McpException("egress blocked: " + check.reason());
        var b = HttpRequest.newBuilder(endpoint).timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        headers.forEach(b::header);
        if (session != null) b.header("Mcp-Session-Id", session);
        if (version != null) b.header("MCP-Protocol-Version", version);
        return b;
    }

    private void notify(String method) {
        String body = Json.write(Json.object().put("jsonrpc", "2.0").put("method", method));
        try {
            HttpResponse<InputStream> r = HTTP.send(base(body).build(), HttpResponse.BodyHandlers.ofInputStream());
            r.body().close();
        } catch (IOException e) {
            throw new McpException("request failed: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new McpException("interrupted");
        }
    }

    private JsonNode rpc(String method, ObjectNode params) {
        long id = ids.incrementAndGet();
        ObjectNode msg = Json.object().put("jsonrpc", "2.0").put("id", id).put("method", method);
        msg.set("params", params);
        HttpResponse<InputStream> r;
        try {
            r = HTTP.send(base(Json.write(msg)).build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw new McpException("request failed: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new McpException("interrupted");
        }
        try (InputStream in = r.body()) {
            if (r.statusCode() == 404 && session != null) throw new SessionGone();
            if (r.statusCode() / 100 != 2) {
                throw new McpException("the MCP server answered " + r.statusCode() + (r.statusCode() == 401 || r.statusCode() == 403 ? " (check its credentials)" : ""));
            }
            r.headers().firstValue("Mcp-Session-Id").ifPresent(s -> {
                if ("initialize".equals(method)) session = s;
            });
            String type = r.headers().firstValue("Content-Type").orElse("").toLowerCase();
            JsonNode reply = type.startsWith("text/event-stream") ? fromStream(in, id) : Json.parse(read(in));
            if (reply == null) throw new McpException("the MCP server sent no reply to " + method);
            if (reply.has("error")) {
                throw new McpException("the MCP server refused " + method + ": " + reply.at("/error/message").asString("error"));
            }
            return reply.path("result");
        } catch (IOException e) {
            throw new McpException("reading the reply failed: " + e.getClass().getSimpleName());
        } catch (RuntimeException e) {
            if (e instanceof McpException || e instanceof SessionGone) throw e;
            throw new McpException("the MCP server sent a reply that is not JSON-RPC");
        }
    }

    private static String read(InputStream in) throws IOException {
        byte[] b = in.readNBytes(MAX_BYTES + 1);
        if (b.length > MAX_BYTES) throw new McpException("the reply is larger than " + MAX_BYTES + " bytes");
        return new String(b, StandardCharsets.UTF_8);
    }

    /** The JSON-RPC response with this id from an SSE stream; requests and notifications from the server are skipped. */
    private static JsonNode fromStream(InputStream in, long id) throws IOException {
        var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        StringBuilder data = new StringBuilder();
        long total = 0;
        String line;
        while ((line = reader.readLine()) != null) {
            total += line.length();
            if (total > MAX_BYTES) throw new McpException("the reply is larger than " + MAX_BYTES + " bytes");
            if (line.isEmpty()) {
                if (!data.isEmpty()) {
                    JsonNode m = Json.parse(data.toString());
                    data.setLength(0);
                    if (m.path("id").asLong(-1) == id && (m.has("result") || m.has("error"))) return m;
                }
            } else if (line.startsWith("data:")) {
                if (!data.isEmpty()) data.append('\n');
                data.append(line.substring(5).stripLeading());
            }
        }
        return data.isEmpty() ? null : Json.parse(data.toString());
    }
}
