package com.lazydevs.agents.tools.readeasy;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * agents.read-easy in application.yaml or in ${AGENTS_HOME}/read-easy.yaml.
 *
 * @param connections databases to read from; the key is what a query names in {@code readerId}
 * @param queryFiles  Read-Easy query files by namespace, as in Read-Easy's own {@code queryFiles}
 * @param tools       the queries agents may call. A query that is not listed here cannot be reached.
 */
@ConfigurationProperties(prefix = "agents.read-easy")
public record ReadEasyProperties(Map<String, Connection> connections, Map<String, List<String>> queryFiles, List<ToolConfig> tools) {

    public ReadEasyProperties {
        connections = connections == null ? Map.of() : Map.copyOf(connections);
        queryFiles = queryFiles == null ? Map.of() : Map.copyOf(queryFiles);
        tools = tools == null ? List.of() : List.copyOf(tools);
    }

    /**
     * @param passwordEnv   the NAME of the environment variable that holds the password, never the password
     * @param tenantSetting PostgreSQL session variable to bind to the tenant, for row-level security policies such as
     *                      {@code USING (tenant_id = current_setting('app.tenant_id', true))}
     */
    public record Connection(String url, String username, String passwordEnv, String tenantSetting, Integer poolSize) {
        public Connection {
            passwordEnv = passwordEnv == null || passwordEnv.isBlank() ? null : passwordEnv;
            tenantSetting = tenantSetting == null || tenantSetting.isBlank() ? null : tenantSetting;
        }

        int poolSizeOrDefault() {
            return poolSize == null ? 5 : Math.clamp(poolSize, 1, 50);
        }
    }

    /**
     * @param query      {@code namespace.queryName}
     * @param tenants    who may use the tool; "*" is every tenant
     * @param sharedData true when every listed tenant may see every row, such as a product catalogue
     * @param args       optional details per argument that a Read-Easy query cannot express
     */
    public record ToolConfig(String name, String description, String query, Set<String> tenants, Boolean sharedData,
                             Map<String, Arg> args, Integer maxRows, Integer timeoutSeconds, Integer maxCalls,
                             Boolean requiresApproval, Boolean resultTrusted, Set<String> scopes) {
        public ToolConfig {
            tenants = tenants == null ? Set.of() : Set.copyOf(tenants);
            args = args == null ? Map.of() : Map.copyOf(args);
        }

        int maxRowsOrDefault() {
            return maxRows == null ? 50 : Math.clamp(maxRows, 1, 1000);
        }

        int timeoutOrDefault() {
            return timeoutSeconds == null ? 10 : Math.clamp(timeoutSeconds, 1, 60);
        }

        boolean allows(String tenant) {
            return tenants.contains("*") || tenants.contains(tenant);
        }
    }

    /**
     * @param description tells the model what to pass
     * @param type        overrides the type the query declares
     * @param values      the only values allowed; required for an argument that is written into the SQL text itself,
     *                    such as a sort column
     */
    public record Arg(String description, String type, List<String> values) {
        public Arg {
            values = values == null ? List.of() : List.copyOf(values);
        }
    }
}
