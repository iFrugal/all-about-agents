package com.lazydevs.agents.server.api;

import com.lazydevs.agents.runtime.agentic.RunStatus;

import java.util.List;
import java.util.Map;
import java.util.Set;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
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

import com.lazydevs.agents.api.agent.AgentDefinition;
import com.lazydevs.agents.server.harness.AgentService;
import com.lazydevs.agents.server.harness.KnowledgeBaseService;
import com.lazydevs.agents.api.store.AgentStore;
import com.lazydevs.agents.server.platform.Metering;
import com.lazydevs.agents.server.tenancy.Principal;
import com.lazydevs.agents.server.tenancy.Role;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.eval.security.SideEffect;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.runtime.api.ApiAgent;
import com.lazydevs.agents.runtime.kb.KbIndex;
import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Harness API: agent definitions, knowledge bases, API-mode calls, agentic runs, and an MCP endpoint. */
@RestController
@RequestMapping("/api/v1")
public class HarnessController {

    private final AgentService agents;
    private final KnowledgeBaseService kbs;
    private final com.lazydevs.agents.providers.ProviderRegistry providers;
    private final com.lazydevs.agents.server.harness.ApiAgentHooks hooks;

    public HarnessController(AgentService agents, KnowledgeBaseService kbs, com.lazydevs.agents.providers.ProviderRegistry providers,
                             com.lazydevs.agents.server.harness.ApiAgentHooks hooks) {
        this.hooks = hooks;
        this.kbs = kbs;
        this.agents = agents;
        this.providers = providers;
    }

    /** Configured LLM providers and whether their credentials are present. Never returns a key. */
    @Operation(summary = "List LLM providers and whether each is ready. Never returns a key")
    @GetMapping("/providers")
    public List<com.lazydevs.agents.providers.ProviderRegistry.Status> listProviders(HttpServletRequest req) {
        Principal.of(req).require(Role.EDITOR);
        return providers.status();
    }

    @Operation(summary = "Save a new version of an agent. Saved versions never change")
    @PostMapping("/agents")
    public AgentService.Saved saveAgent(HttpServletRequest req, @RequestBody AgentDefinition def) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return agents.save(p.tenant(), p.actor(), def);
    }

    @Operation(summary = "List every saved agent version")
    @GetMapping("/agents")
    public List<AgentStore.AgentRow> listAgents(HttpServletRequest req) {
        return agents.list(Principal.of(req).require(Role.VIEWER).tenant());
    }

    @Operation(summary = "Get an agent definition, the newest version unless one is given")
    @GetMapping("/agents/{name}")
    public AgentDefinition getAgent(HttpServletRequest req, @PathVariable String name, @RequestParam(required = false) String version) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return agents.find(p.tenant(), name, version).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /** A tool the platform offers. {@code args} is the JSON Schema of its arguments. */
    public record PlatformTool(String name, String description, SideEffect sideEffect, JsonNode args, boolean requiresApproval, Set<String> scopes) {}

    @Operation(summary = "List the tools the platform offers agentic agents, such as database lookups. An agent uses one by listing its name")
    @GetMapping("/platform-tools")
    public List<PlatformTool> listPlatformTools(HttpServletRequest req) {
        return agents.platformTools(Principal.of(req).require(Role.VIEWER).tenant()).stream()
                .map(p -> new PlatformTool(p.name(), p.description(), p.sideEffect(), p.argsSchema(), p.requiresApproval(), p.scopes())).toList();
    }

    @Operation(summary = "List the hooks this server has for API-mode agents. An agent runs the ones it names in api.hooks")
    @GetMapping("/agent-hooks")
    public List<String> listAgentHooks(HttpServletRequest req) {
        Principal.of(req).require(Role.VIEWER);
        return List.copyOf(hooks.names());
    }

    public record KbRequest(String folder, Set<String> access) {}

    @Operation(summary = "Create or re-index a knowledge base from a workspace folder")
    @PutMapping("/knowledge-bases/{name}")
    public KnowledgeBaseService.KbSaved putKnowledgeBase(HttpServletRequest req, @PathVariable String name, @RequestBody KbRequest body) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return agents.putKnowledgeBase(p.tenant(), p.actor(), name, body.folder(), body.access());
    }

    /** {@code folder} is set for source type "folder"; {@code access} empty means everyone in the tenant. */
    public record KbRow(String name, String sourceType, String folder, List<String> access) {}

    @Operation(summary = "List knowledge bases")
    @GetMapping("/knowledge-bases")
    public List<KbRow> listKnowledgeBases(HttpServletRequest req) {
        return kbs.list(Principal.of(req).require(Role.VIEWER).tenant()).stream()
                .map(k -> new KbRow(k.name(), k.sourceType(), k.sourceOptions().path("folder").asString(null), k.access().stream().sorted().toList()))
                .toList();
    }

    /** {@code groups} are the access groups to search as, as in an agentic run. */
    public record KbSearchRequest(String query, Integer topK, KbIndex.Mode mode, Set<String> groups) {}

    @Operation(summary = "Search a knowledge base the way an agent would")
    @PostMapping("/knowledge-bases/{name}/search")
    public List<KbIndex.Result> searchKnowledgeBase(HttpServletRequest req, @PathVariable String name, @RequestBody KbSearchRequest body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        if (body.query() == null || body.query().isBlank()) throw new IllegalArgumentException("query is required");
        int k = body.topK() == null ? 4 : Math.clamp(body.topK(), 1, 50);
        KbIndex kb = kbs.get(p.tenant(), name);
        if (kb == null) throw new IllegalArgumentException("no knowledge base " + name);
        return kb.search(body.query(), k, body.mode() == null ? KbIndex.Mode.HYBRID : body.mode(),
                body.groups() == null ? Set.of() : body.groups());
    }

    /**
     * API mode: {instructions?, data?, prompt} in, {output, valid, errors, model, traceId} out. 422 when the model
     * answered but the output failed its schema; 429, 503 or 502 when no model answered (see {@code failure}).
     */
    @Operation(summary = "Call an API-mode agent and get structured output")
    @ApiResponse(responseCode = "200", description = "The output matches the agent's schema")
    @ApiResponse(responseCode = "422", description = "The model answered but the output failed its schema: see errors", content = @Content(schema = @Schema(implementation = InvokeResult.class)))
    @ApiResponse(responseCode = "429", description = "Every model refused for rate limits. Retry later", content = @Content(schema = @Schema(implementation = InvokeResult.class)))
    @ApiResponse(responseCode = "502", description = "The providers rejected the request (authentication, bad request, content filter)", content = @Content(schema = @Schema(implementation = InvokeResult.class)))
    @ApiResponse(responseCode = "503", description = "No model was reachable (outage, timeout, circuit open). Retry later", content = @Content(schema = @Schema(implementation = InvokeResult.class)))
    @PostMapping("/agents/{name}/invoke")
    public ResponseEntity<InvokeResult> invokeAgent(HttpServletRequest req, @PathVariable String name, @RequestParam(required = false) String version,
                                                      @RequestBody ApiAgent.Request body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        var res = agents.invoke(p.tenant(), p.actor(), name, version, body);
        return ResponseEntity.status(status(res.failure())).body(InvokeResult.of(res));
    }

    /** What an MCP client is told when a call has no valid output: which kind of failure, then the details. */
    static String failureText(ApiAgent.Result out) {
        String details = String.join("; ", out.errors());
        if (out.failure() == null) return "Output failed validation: " + details;
        return switch (out.failure()) {
            case INVALID_OUTPUT -> "Output failed validation: " + details;
            case HOOK_REJECTED -> "Refused: " + details;
            case REPLY_REJECTED -> "The model's reply was not usable: " + details;
            case RATE_LIMITED -> "The model provider is rate-limiting requests; retry later. " + details;
            case UNAVAILABLE -> "No model was reachable (outage, timeout or circuit open); retry later. " + details;
            case REJECTED -> "The model provider rejected the request (authentication, bad request or content filter). " + details;
        };
    }

    static HttpStatus status(ApiAgent.Failure failure) {
        if (failure == null) return HttpStatus.OK;
        return switch (failure) {
            case INVALID_OUTPUT -> HttpStatus.UNPROCESSABLE_ENTITY;
            case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case REJECTED -> HttpStatus.BAD_GATEWAY;
            case HOOK_REJECTED, REPLY_REJECTED -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
    }

    /**
     * {@code requestId} also finds the stored trace: GET /traces/{requestId}. {@code failure} is null when valid,
     * else invalid_output, hook_rejected (the request), reply_rejected (the model's reply; all three 422), rate_limited,
     * unavailable or rejected. {@code notices} says what else the caller should know, such as that passages were left out
     * because the call named none of their access groups.
     */
    public record InvokeResult(JsonNode output, boolean valid, List<String> errors, String model, String requestId, Usage usage, String failure,
                               List<String> notices) {
        static InvokeResult of(ApiAgent.Result res) {
            return new InvokeResult(res.output(), res.valid(), res.errors(), res.model(), res.trace().caseId(), res.trace().usage(),
                    res.failure() == null ? null : res.failure().value(), res.notices());
        }
    }

    public record AgentRunRequest(String task, String version, Set<String> groups) {}

    @Operation(summary = "Start an agentic run")
    @ApiResponse(responseCode = "202", description = "Started. Poll the run for its result")
    @PostMapping("/agents/{name}/runs")
    public ResponseEntity<RunStarted> startAgentRun(HttpServletRequest req, @PathVariable String name, @RequestBody AgentRunRequest body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        if (body.task() == null || body.task().isBlank()) throw new IllegalArgumentException("task is required");
        String id = agents.start(p.tenant(), p.actor(), name, body.version(), body.task(), body.groups() == null ? Set.of() : body.groups());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new RunStarted(id, RunStatus.RUNNING.value()));
    }

    public record RunStarted(String runId, String status) {}

    public record CancelResult(String runId, boolean cancelRequested) {}

    @Operation(summary = "List agentic runs, newest first")
    @GetMapping("/agent-runs")
    public List<AgentService.RunState> listAgentRuns(HttpServletRequest req, @RequestParam(required = false) String agent,
                                                     @RequestParam(defaultValue = "50") int limit) {
        return agents.runs(Principal.of(req).require(Role.VIEWER).tenant(), agent, Math.clamp(limit, 1, 500));
    }

    @Operation(summary = "Get the state of an agentic run")
    @GetMapping("/agent-runs/{id}")
    public AgentService.RunState getAgentRun(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return agents.run(p.tenant(), id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Operation(summary = "Start an interrupted agentic run again from its task, as a new run")
    @ApiResponse(responseCode = "202", description = "Started. Poll the new run for its result")
    @PostMapping("/agent-runs/{id}/restart")
    public ResponseEntity<RunStarted> restartAgentRun(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        try {
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(new RunStarted(agents.restart(p.tenant(), p.actor(), id), RunStatus.RUNNING.value()));
        } catch (java.util.NoSuchElementException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    @Operation(summary = "Ask an agentic run to stop")
    @DeleteMapping("/agent-runs/{id}")
    public CancelResult cancelAgentRun(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return new CancelResult(id, agents.cancel(p.tenant(), p.actor(), id));
    }

    // ---- MCP (Streamable HTTP, JSON responses) ------------------------------------------------------

    static final List<String> MCP_VERSIONS = List.of("2025-11-25", "2025-06-18", "2025-03-26");

    /**
     * Exposes this tenant's API-mode agents as MCP tools ("agent_<name>"), so any MCP client can call them with
     * the caller's own key and role. Same authentication, quotas, tracing and output validation as /invoke.
     */
    @Operation(summary = "MCP endpoint (Streamable HTTP): API-mode agents as tools")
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
                    r.putObject("serverInfo").put("name", "agents-runtime").put("version", "0.1.0");
                }
                case "ping" -> res.putObject("result");
                case "tools/list" -> {
                    var tools = res.putObject("result").putArray("tools");
                    java.util.Set<String> seen = new java.util.HashSet<>();
                    for (var row : agents.list(p.tenant())) {
                        String name = row.name();
                        if (!"api".equals(row.kind()) || !seen.add(name)) continue;
                        AgentDefinition def;
                        try {
                            def = agents.callable(p.tenant(), name).orElse(null);
                        } catch (IllegalArgumentException unpublished) {
                            def = null;
                        }
                        if (def == null || !"api".equals(def.kind())) continue;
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
                            .put("text", out.valid() ? Json.write(out.output()) : failureText(out));
                    if (out.valid() && out.output() != null && out.output().isObject()) r.set("structuredContent", out.output());
                    r.put("isError", !out.valid());
                    if (!out.notices().isEmpty()) r.putObject("_meta").set("com.lazydevs.agents/notices", Json.tree(out.notices()));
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
