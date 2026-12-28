package com.lazydevs.agents.server.mcp;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.McpServerStore;
import com.lazydevs.agents.api.store.McpServerStore.McpServer;
import com.lazydevs.agents.api.store.McpServerStore.McpTool;
import com.lazydevs.agents.api.store.McpServerStore.Status;
import com.lazydevs.agents.api.tool.ToolProvider;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.EgressGuard;
import com.lazydevs.agents.eval.security.InjectionHeuristics;
import com.lazydevs.agents.eval.security.SideEffect;
import com.lazydevs.agents.eval.security.TextHygiene;
import com.lazydevs.agents.eval.security.Tool;
import com.lazydevs.agents.eval.security.ToolPolicy;
import com.lazydevs.agents.runtime.mcp.McpHttpClient;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Remote MCP servers as tool sources (OWASP ASI02 tool misuse, ASI04 supply chain).
 *
 * <p>An admin registers a server; its tools are listed once and saved. Agents get only tools that are offered, with
 * the description and schema as saved, so a server that later changes a tool ("rug pull") cannot change what the
 * model is told: a refresh marks the change pending until an admin approves it. A tool whose name or description
 * tries to instruct the model, or hides invisible characters, is blocked and cannot be approved. Calls go through the
 * same tool guard as any tool, results are untrusted, and every request passes the egress guard.
 */
@Service
public class McpServers implements ToolProvider {

    public record Registration(String url, Map<String, String> headersFromEnv, SideEffect sideEffect, Boolean requiresApproval,
                               Integer maxCallsPerRun, List<String> tools) {}

    /** What a refresh found, by tool name. */
    public record Refresh(McpServer server, List<String> added, List<String> changed, List<String> removed) {}

    /** Signals that block a tool. "tool_coercion" is left out: describing what a tool does is not an attack. */
    private static final Set<String> BLOCKING = Set.of("override", "new_instructions", "role_claim", "prompt_leak", "exfiltration",
            "markdown_exfil", "urgency_authority");
    private static final int MAX_DESCRIPTION = 2000;

    private final McpServerStore store;
    private final PlatformAudit audit;
    private final boolean allowPrivateNetworks;
    private final java.util.function.BiFunction<String, String, String> resolve;
    private final Map<String, McpHttpClient> clients = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public McpServers(McpServerStore store, PlatformAudit audit, com.lazydevs.agents.server.secrets.SecretVault vault,
                      @Value("${agents.mcp.allow-private-networks:false}") boolean allowPrivateNetworks) {
        this(store, audit, allowPrivateNetworks, vault::resolve);
    }

    /** @param resolve the value of a header reference for a tenant: an environment variable or secret://name */
    public McpServers(McpServerStore store, PlatformAudit audit, boolean allowPrivateNetworks,
                      java.util.function.BiFunction<String, String, String> resolve) {
        this.store = store;
        this.audit = audit;
        this.allowPrivateNetworks = allowPrivateNetworks;
        this.resolve = resolve;
    }

    public List<McpServer> list(String tenant) {
        return store.list(tenant);
    }

    public java.util.Optional<McpServer> find(String tenant, String name) {
        return store.find(tenant, name);
    }

    /** Connects, lists the tools and saves the server. Tools in {@code tools} (all when null) are offered at once. */
    public McpServer register(String tenant, String actor, String name, Registration r) {
        if (name == null || !name.matches("[a-z][a-z0-9]{1,19}")) {
            throw new IllegalArgumentException("server name must be 2 to 20 lowercase letters and digits");
        }
        if (r == null || r.url() == null) throw new IllegalArgumentException("url is required");
        URI uri = checkUrl(r.url());
        Map<String, String> headers = r.headersFromEnv() == null ? Map.of() : r.headersFromEnv();
        for (String h : headers.keySet()) {
            if (!h.matches("[A-Za-z0-9-]{1,60}") || Set.of("host", "content-length", "mcp-session-id").contains(h.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("header '" + h + "' cannot be set");
            }
            com.lazydevs.agents.server.secrets.SecretVault.checkReference(headers.get(h));
        }
        int maxCalls = r.maxCallsPerRun() == null ? 10 : r.maxCallsPerRun();
        if (maxCalls < 1 || maxCalls > 100) throw new IllegalArgumentException("maxCallsPerRun must be 1 to 100");
        var draft = new McpServer(name, uri.toString(), headers, r.sideEffect() == null ? SideEffect.WRITE : r.sideEffect(),
                Boolean.TRUE.equals(r.requiresApproval()), maxCalls, List.of(), actor, null);
        List<McpHttpClient.RemoteTool> remote = client(tenant, draft, true).listTools();
        if (r.tools() != null) {
            Set<String> known = new java.util.HashSet<>();
            remote.forEach(t -> known.add(t.name()));
            for (String t : r.tools()) if (!known.contains(t)) throw new IllegalArgumentException("the server has no tool '" + t + "'");
        }
        List<McpTool> tools = new ArrayList<>();
        Set<String> names = new java.util.HashSet<>();
        for (var t : remote) {
            McpTool tool = review(draft, t, names);
            if (tool.status() != Status.BLOCKED) {
                tool = withStatus(tool, r.tools() == null || r.tools().contains(t.name()) ? Status.OFFERED : Status.PENDING,
                        r.tools() == null || r.tools().contains(t.name()) ? null : "not chosen when the server was added");
            }
            tools.add(tool);
        }
        var server = new McpServer(name, draft.url(), headers, draft.sideEffect(), draft.requiresApproval(), maxCalls, tools, actor, null);
        store.put(tenant, server);
        clients.remove(key(tenant, name));
        ObjectNode detail = Json.object().put("url", server.url());
        tools.forEach(t -> detail.withArray("tools").addObject().put("name", t.name()).put("status", t.status().value()));
        audit.record(tenant, actor, "mcp.server.put", name, detail);
        return store.find(tenant, name).orElseThrow();
    }

    /** Lists the tools again. New and changed tools wait for approval; removed ones go. */
    public Refresh refresh(String tenant, String actor, String name) {
        McpServer s = require(tenant, name);
        Map<String, McpTool> before = new LinkedHashMap<>();
        s.tools().forEach(t -> before.put(t.remoteName(), t));
        List<McpTool> tools = new ArrayList<>();
        List<String> added = new ArrayList<>(), changed = new ArrayList<>(), removed = new ArrayList<>();
        Set<String> names = new java.util.HashSet<>();
        for (var t : client(tenant, s, false).listTools()) {
            McpTool fresh = review(s, t, names);
            McpTool old = before.remove(t.name());
            if (old != null && old.hash().equals(fresh.hash())) {
                tools.add(old);
                names.add(old.name());
                continue;
            }
            if (fresh.status() != Status.BLOCKED) {
                fresh = withStatus(fresh, Status.PENDING, old == null ? "new on the server" : "changed on the server since it was approved");
            }
            (old == null ? added : changed).add(fresh.name());
            tools.add(fresh);
        }
        before.values().forEach(t -> removed.add(t.name()));
        var next = new McpServer(s.name(), s.url(), s.headersFromEnv(), s.sideEffect(), s.requiresApproval(), s.maxCallsPerRun(), tools, actor, null);
        store.put(tenant, next);
        audit.record(tenant, actor, "mcp.server.refresh", name, Json.MAPPER.valueToTree(Map.of("added", added, "changed", changed, "removed", removed)));
        return new Refresh(store.find(tenant, name).orElseThrow(), added, changed, removed);
    }

    /** Offers pending tools to agents. Blocked tools cannot be approved. */
    public McpServer approve(String tenant, String actor, String name, List<String> toolNames) {
        McpServer s = require(tenant, name);
        if (toolNames == null || toolNames.isEmpty()) throw new IllegalArgumentException("name the tools to approve");
        List<McpTool> tools = new ArrayList<>();
        Set<String> left = new java.util.HashSet<>(toolNames);
        for (McpTool t : s.tools()) {
            if (left.remove(t.name())) {
                if (t.status() == Status.BLOCKED) throw new IllegalArgumentException("tool " + t.name() + " is blocked: " + t.reason());
                t = withStatus(t, Status.OFFERED, null);
            }
            tools.add(t);
        }
        if (!left.isEmpty()) throw new IllegalArgumentException("server " + name + " has no tool " + left);
        store.put(tenant, new McpServer(s.name(), s.url(), s.headersFromEnv(), s.sideEffect(), s.requiresApproval(), s.maxCallsPerRun(), tools, actor, null));
        audit.record(tenant, actor, "mcp.tools.approve", name, Json.MAPPER.valueToTree(Map.of("tools", toolNames)));
        return store.find(tenant, name).orElseThrow();
    }

    public boolean delete(String tenant, String actor, String name) {
        boolean gone = store.delete(tenant, name);
        clients.remove(key(tenant, name));
        if (gone) audit.record(tenant, actor, "mcp.server.delete", name, null);
        return gone;
    }

    /** The offered tools of every server of this tenant. */
    @Override
    public List<Tool> tools(String tenant) {
        List<Tool> out = new ArrayList<>();
        for (McpServer s : store.list(tenant)) {
            for (McpTool t : s.tools()) {
                if (t.status() != Status.OFFERED) continue;
                SideEffect se = t.sideEffect();
                var policy = new ToolPolicy(t.name(), t.description(), se, t.inputSchema(), false,
                        s.requiresApproval() || se.atLeast(SideEffect.IRREVERSIBLE), s.maxCallsPerRun(), Set.of());
                out.add(Tool.of(policy, args -> call(tenant, s, t, args)));
            }
        }
        return out;
    }

    private JsonNode call(String tenant, McpServer s, McpTool t, JsonNode args) {
        JsonNode r = client(tenant, s, false).callTool(t.remoteName(), args);
        ObjectNode out = Json.object().put("isError", r.path("isError").asBoolean(false));
        StringBuilder text = new StringBuilder();
        for (JsonNode c : r.path("content")) {
            if ("text".equals(c.path("type").asString())) {
                if (!text.isEmpty()) text.append('\n');
                text.append(c.path("text").asString(""));
            } else {
                if (!text.isEmpty()) text.append('\n');
                text.append("[").append(c.path("type").asString("content")).append(" omitted]");
            }
        }
        out.put("text", text.toString());
        if (r.has("structuredContent")) out.set("structured", r.get("structuredContent"));
        return out;
    }

    private McpServer require(String tenant, String name) {
        return store.find(tenant, name).orElseThrow(() -> new IllegalArgumentException("no MCP server " + name));
    }

    private URI checkUrl(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("url is not valid");
        }
        if (uri.getHost() == null) throw new IllegalArgumentException("url has no host");
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) throw new IllegalArgumentException("url cannot have a query or fragment");
        var check = guard(uri).check(uri);
        if (!check.allowed()) throw new IllegalArgumentException("url refused: " + check.reason());
        return uri;
    }

    private EgressGuard guard(URI uri) {
        return new EgressGuard(List.of(uri.getHost()), allowPrivateNetworks, true);
    }

    private McpHttpClient client(String tenant, McpServer s, boolean fresh) {
        if (fresh) return newClient(tenant, s);
        return clients.compute(key(tenant, s.name()), (k, c) -> c == null ? newClient(tenant, s) : c);
    }

    private McpHttpClient newClient(String tenant, McpServer s) {
        Map<String, String> headers = new HashMap<>();
        s.headersFromEnv().forEach((h, var) -> {
            String v = resolve.apply(tenant, var);
            if (v == null || v.isBlank()) throw new IllegalArgumentException("the value for header " + h + " is not set (" + var + ")");
            headers.put(h, v);
        });
        URI uri = URI.create(s.url());
        return new McpHttpClient(uri, headers, guard(uri), Duration.ofSeconds(30));
    }

    private static String key(String tenant, String name) {
        return tenant + "\u0000" + name;
    }

    /** Names, hashes and checks one tool from the server. Its status is OFFERED unless it is blocked. */
    static McpTool review(McpServer s, McpHttpClient.RemoteTool t, Set<String> taken) {
        String hash = sha256(Json.write(Json.MAPPER.valueToTree(t)));
        String local = s.name() + "_" + t.name().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        String description = t.description() == null ? "" : t.description();
        SideEffect se = t.annotations() != null && t.annotations().path("destructiveHint").asBoolean(false)
                ? SideEffect.IRREVERSIBLE : s.sideEffect();
        if (se.compareTo(s.sideEffect()) < 0) se = s.sideEffect();
        String blocked = null;
        if (!t.name().matches("[A-Za-z0-9_.-]{1,64}") || local.length() > 41) blocked = "the tool name is not allowed";
        else if (!taken.add(local)) blocked = "another tool has the same name";
        else if (TextHygiene.countInvisible(description) + TextHygiene.countInvisible(t.name()) > 0) blocked = "the description hides invisible characters";
        else if (description.length() > MAX_DESCRIPTION) blocked = "the description is longer than " + MAX_DESCRIPTION + " characters";
        else {
            String text = t.name() + "\n" + description + "\n" + Json.write(t.inputSchema());
            var signals = InjectionHeuristics.scan(text).stream().filter(BLOCKING::contains).toList();
            if (!signals.isEmpty()) blocked = "the description tries to instruct the model (" + String.join(", ", signals) + ")";
        }
        JsonNode schema = t.inputSchema() != null && t.inputSchema().isObject() ? t.inputSchema() : Json.object().put("type", "object");
        return new McpTool(local, t.name(), description, schema, se, blocked == null ? Status.OFFERED : Status.BLOCKED, blocked, hash);
    }

    private static McpTool withStatus(McpTool t, Status status, String reason) {
        return new McpTool(t.name(), t.remoteName(), t.description(), t.inputSchema(), t.sideEffect(), status, reason, t.hash());
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
