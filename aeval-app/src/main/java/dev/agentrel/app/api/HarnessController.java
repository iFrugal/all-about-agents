package dev.agentrel.app.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import dev.agentrel.app.harness.AgentDefinition;
import dev.agentrel.app.harness.AgentService;
import dev.agentrel.app.platform.Metering;
import dev.agentrel.app.tenancy.Principal;
import dev.agentrel.app.tenancy.Role;
import dev.agentrel.core.json.Json;
import dev.agentrel.core.security.SecretRedactor;
import dev.agentrel.harness.api.ApiAgent;
import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Harness API: agent definitions, knowledge bases, API-mode calls, agentic runs, and an MCP endpoint. */
@RestController
@RequestMapping("/api/v1")
public class HarnessController {

    private final AgentService agents;
    private final dev.agentrel.app.providers.ProviderRegistry providers;

    public HarnessController(AgentService agents, dev.agentrel.app.providers.ProviderRegistry providers) {
        this.agents = agents;
        this.providers = providers;
    }

    /** Configured LLM providers and whether their credentials are present. Never returns a key. */
    @GetMapping("/providers")
    public List<dev.agentrel.app.providers.ProviderRegistry.Status> providers(HttpServletRequest req) {
        Principal.of(req).require(Role.EDITOR);
        return providers.status();
    }

    @PostMapping("/agents")
    public AgentService.Saved save(HttpServletRequest req, @RequestBody AgentDefinition def) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return agents.save(p.tenant(), p.actor(), def);
    }

    @GetMapping("/agents")
    public List<Map<String, Object>> list(HttpServletRequest req) {
        return agents.list(Principal.of(req).require(Role.VIEWER).tenant());
    }

    @GetMapping("/agents/{name}")
    public AgentDefinition get(HttpServletRequest req, @PathVariable String name, @RequestParam(required = false) String version) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return agents.find(p.tenant(), name, version).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public record KbRequest(String folder, Set<String> access) {}

    @PutMapping("/knowledge-bases/{name}")
    public Map<String, Object> putKb(HttpServletRequest req, @PathVariable String name, @RequestBody KbRequest body) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return agents.putKnowledgeBase(p.tenant(), p.actor(), name, body.folder(), body.access());
    }

    /** API mode: {instructions?, data?, prompt} in, {output, valid, errors, model, traceId} out. 422 when the output fails its schema. */
    @PostMapping("/agents/{name}/invoke")
    public ResponseEntity<Map<String, Object>> invoke(HttpServletRequest req, @PathVariable String name, @RequestParam(required = false) String version,
                                                      @RequestBody ApiAgent.Request body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        var res = agents.invoke(p.tenant(), p.actor(), name, version, body);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("output", res.output());
        out.put("valid", res.valid());
        out.put("errors", res.errors());
        out.put("model", res.model());
        out.put("requestId", res.trace().caseId());
        out.put("usage", res.trace().usage());
        return ResponseEntity.status(res.valid() ? HttpStatus.OK : HttpStatus.UNPROCESSABLE_ENTITY).body(out);
    }

    public record RunRequest(String task, String version, Set<String> groups) {}

    @PostMapping("/agents/{name}/runs")
    public ResponseEntity<Map<String, String>> start(HttpServletRequest req, @PathVariable String name, @RequestBody RunRequest body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        if (body.task() == null || body.task().isBlank()) throw new IllegalArgumentException("task is required");
        String id = agents.start(p.tenant(), p.actor(), name, body.version(), body.task(), body.groups() == null ? Set.of() : body.groups());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("runId", id, "status", "running"));
    }

    @GetMapping("/agent-runs/{id}")
    public AgentService.RunState run(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return agents.run(p.tenant(), id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @DeleteMapping("/agent-runs/{id}")
    public Map<String, Object> cancel(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return Map.of("runId", id, "cancelRequested", agents.cancel(p.tenant(), p.actor(), id));
    }

    // ---- MCP (Streamable HTTP, JSON responses) ------------------------------------------------------

    static final List<String> MCP_VERSIONS = List.of("2025-11-25", "2025-06-18", "2025-03-26");

    /**
     * Exposes this tenant's API-mode agents as MCP tools ("agent_<name>"), so any MCP client can call them with
     * the caller's own key and role. Same authentication, quotas, tracing and output validation as /invoke.
     */
    @PostMapping("/mcp")
    public ResponseEntity<JsonNode> mcp(HttpServletRequest req, @RequestBody JsonNode msg) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        String method = msg.path("method").asString("");
        JsonNode id = msg.get("id");
        if (id == null || id.isNull()) {
            return ResponseEntity.accepted().build();
        }
        ObjectNode res = Json.object().put("jsonrpc", "2.0");
        res.set("id", id);
        try {
            switch (method) {
                case "initialize" -> {
                    String asked = msg.at("/params/protocolVersion").asString("");
                    ObjectNode r = res.putObject("result");
                    r.put("protocolVersion", MCP_VERSIONS.contains(asked) ? asked : MCP_VERSIONS.get(0));
                    r.putObject("capabilities").putObject("tools").put("listChanged", false);
                    r.putObject("serverInfo").put("name", "aeval-harness").put("version", "0.1.0");
                }
                case "ping" -> res.putObject("result");
                case "tools/list" -> {
                    var tools = res.putObject("result").putArray("tools");
                    java.util.Set<String> seen = new java.util.HashSet<>();
                    for (var row : agents.list(p.tenant())) {
                        String name = (String) row.get("name");
                        if (!"api".equals(row.get("kind")) || !seen.add(name)) continue;
                        var def = agents.find(p.tenant(), name, null).orElseThrow();
                        var t = tools.addObject().put("name", "agent_" + name.replace('-', '_'))
                                .put("description", "Agent " + name + "@" + def.version() + ". " + firstLine(def.api().instructions()));
                        t.set("inputSchema", Json.parse("""
                                {"type":"object","properties":{"prompt":{"type":"string"},"data":{"type":"object"}},"required":["prompt"]}"""));
                        if (def.api().outputSchema() != null) t.set("outputSchema", def.api().outputSchema());
                    }
                }
                case "tools/call" -> {
                    p.require(Role.EDITOR);
                    String tool = msg.at("/params/name").asString("");
                    if (!tool.startsWith("agent_")) throw new IllegalArgumentException("unknown tool " + tool);
                    String agent = tool.substring(6).replace('_', '-');
                    JsonNode args = msg.at("/params/arguments");
                    var out = agents.invoke(p.tenant(), p.actor(), agent, null,
                            new ApiAgent.Request(null, args.get("data"), args.path("prompt").asString(""), Set.of()));
                    ObjectNode r = res.putObject("result");
                    r.putArray("content").addObject().put("type", "text")
                            .put("text", out.valid() ? Json.write(out.output()) : "Output failed validation: " + String.join("; ", out.errors()));
                    if (out.valid() && out.output() != null && out.output().isObject()) r.set("structuredContent", out.output());
                    r.put("isError", !out.valid());
                }
                default -> res.putObject("error").put("code", -32601).put("message", "method not found: " + method);
            }
        } catch (ResponseStatusException e) {
            res.remove("result");
            res.putObject("error").put("code", -32001).put("message", "forbidden");
        } catch (IllegalArgumentException | Metering.QuotaExceeded e) {
            res.remove("result");
            res.putObject("error").put("code", -32602).put("message", SecretRedactor.global().redact(String.valueOf(e.getMessage())));
        }
        return ResponseEntity.ok(res);
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        String l = s.strip().lines().findFirst().orElse("");
        return l.length() > 200 ? l.substring(0, 200) : l;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }

    @ExceptionHandler(Metering.QuotaExceeded.class)
    public ResponseEntity<Map<String, String>> quota(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", e.getMessage()));
    }
}
