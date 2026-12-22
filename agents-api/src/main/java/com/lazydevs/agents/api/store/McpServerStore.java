package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.lazydevs.agents.eval.security.SideEffect;
import tools.jackson.databind.JsonNode;

/**
 * Remote MCP servers a tenant uses as tool sources, with the tool list an admin approved. Agents see only approved
 * tools, with the description and schema as approved, so a server that changes a tool later cannot change what the
 * model is told until an admin looks at the change.
 */
public interface McpServerStore {

    /** Offered to agents, waiting for an admin (new or changed on the server), or blocked (failed a safety check). */
    enum Status { OFFERED, PENDING, BLOCKED;
        public String value() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /**
     * One tool. {@code name} is what agents list ("server_tool"); {@code remoteName} is the server's. {@code hash}
     * covers the server's name, description, schema and annotations, to see changes. {@code sideEffect} is the
     * server's default, raised to irreversible when the server marks the tool destructive.
     */
    record McpTool(String name, String remoteName, String description, JsonNode inputSchema, SideEffect sideEffect,
                   Status status, String reason, String hash) {}

    /**
     * {@code headersFromEnv} maps a header to the environment variable (or secret reference) that holds its value.
     * {@code sideEffect} is the default for its tools; read-only hints from the server never lower it.
     */
    record McpServer(String name, String url, Map<String, String> headersFromEnv, SideEffect sideEffect, boolean requiresApproval,
                     int maxCallsPerRun, List<McpTool> tools, String updatedBy, Timestamp updatedAt) {
        public McpServer {
            headersFromEnv = headersFromEnv == null ? Map.of() : Map.copyOf(headersFromEnv);
            tools = tools == null ? List.of() : List.copyOf(tools);
        }
    }

    /** Creates or replaces the server. */
    void put(String tenant, McpServer server);

    Optional<McpServer> find(String tenant, String name);

    List<McpServer> list(String tenant);

    boolean delete(String tenant, String name);
}
