package com.lazydevs.agents.server.api;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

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
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.lazydevs.agents.api.store.McpServerStore.McpServer;
import com.lazydevs.agents.api.store.McpServerStore.McpTool;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.eval.security.SideEffect;
import com.lazydevs.agents.runtime.mcp.McpHttpClient;
import com.lazydevs.agents.server.mcp.McpServers;
import com.lazydevs.agents.server.tenancy.Principal;
import com.lazydevs.agents.server.tenancy.Role;

import io.swagger.v3.oas.annotations.Operation;
import tools.jackson.databind.JsonNode;

/** Remote MCP servers whose tools agentic agents can use. Administrators change them; anyone can look. */
@RestController
@RequestMapping("/api/v1")
public class McpServerController {

    private final McpServers servers;

    public McpServerController(McpServers servers) {
        this.servers = servers;
    }

    /** {@code status}: offered (agents can use it), pending (waits for an admin) or blocked (failed a safety check). */
    public record McpToolView(String name, String remoteName, String description, JsonNode inputSchema, SideEffect sideEffect,
                              String status, String reason) {
        static McpToolView of(McpTool t) {
            return new McpToolView(t.name(), t.remoteName(), t.description(), t.inputSchema(), t.sideEffect(), t.status().value(), t.reason());
        }
    }

    /** {@code headersFromEnv} names where header values come from, never the values. */
    public record McpServerView(String name, String url, Map<String, String> headersFromEnv, SideEffect sideEffect, boolean requiresApproval,
                                int maxCallsPerRun, List<McpToolView> tools, String updatedBy, String updatedAt) {
        static McpServerView of(McpServer s) {
            return new McpServerView(s.name(), s.url(), s.headersFromEnv(), s.sideEffect(), s.requiresApproval(), s.maxCallsPerRun(),
                    s.tools().stream().map(McpToolView::of).toList(), s.updatedBy(), s.updatedAt() == null ? null : s.updatedAt().toInstant().toString());
        }
    }

    public record McpRefreshView(McpServerView server, List<String> added, List<String> changed, List<String> removed) {}

    public record McpApproval(List<String> tools) {}

    @Operation(summary = "List MCP servers and their tools")
    @GetMapping("/mcp-servers")
    public List<McpServerView> list(HttpServletRequest req) {
        return servers.list(Principal.of(req).require(Role.VIEWER).tenant()).stream().map(McpServerView::of).toList();
    }

    @Operation(summary = "Get one MCP server and its tools")
    @GetMapping("/mcp-servers/{name}")
    public McpServerView get(HttpServletRequest req, @PathVariable String name) {
        return servers.find(Principal.of(req).require(Role.VIEWER).tenant(), name).map(McpServerView::of)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Operation(summary = "Add or replace an MCP server: connects, lists its tools and offers the ones chosen (all when tools is empty)")
    @PutMapping("/mcp-servers/{name}")
    public McpServerView put(HttpServletRequest req, @PathVariable String name, @RequestBody McpServers.Registration body) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        return McpServerView.of(servers.register(p.tenant(), p.actor(), name, body));
    }

    @Operation(summary = "List the server's tools again. New and changed tools wait for approval; removed ones go")
    @PostMapping("/mcp-servers/{name}/refresh")
    public McpRefreshView refresh(HttpServletRequest req, @PathVariable String name) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        var r = servers.refresh(p.tenant(), p.actor(), name);
        return new McpRefreshView(McpServerView.of(r.server()), r.added(), r.changed(), r.removed());
    }

    @Operation(summary = "Offer pending tools to agents. Blocked tools cannot be approved")
    @PostMapping("/mcp-servers/{name}/approve")
    public McpServerView approve(HttpServletRequest req, @PathVariable String name, @RequestBody McpApproval body) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        return McpServerView.of(servers.approve(p.tenant(), p.actor(), name, body.tools()));
    }

    @Operation(summary = "Remove an MCP server. Agents that list its tools stop working until they are changed")
    @DeleteMapping("/mcp-servers/{name}")
    public ResponseEntity<Void> delete(HttpServletRequest req, @PathVariable String name) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        return servers.delete(p.tenant(), p.actor(), name) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }

    @ExceptionHandler(McpHttpClient.McpException.class)
    public ResponseEntity<Map<String, String>> upstream(McpHttpClient.McpException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }
}
