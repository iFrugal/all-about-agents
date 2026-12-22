package com.lazydevs.agents.tools.readeasy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import com.lazydevs.agents.api.tool.ToolProvider;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SideEffect;
import com.lazydevs.agents.eval.security.Tool;
import com.lazydevs.agents.eval.security.ToolPolicy;
import com.lazydevs.agents.tools.readeasy.ReadEasyProperties.Arg;
import com.lazydevs.agents.tools.readeasy.ReadEasyProperties.Connection;
import com.lazydevs.agents.tools.readeasy.ReadEasyProperties.ToolConfig;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import lazydevs.persistence.jdbc.general.JdbcGeneralReader;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Read-Easy queries as agent tools. The whole configuration is checked when this is built; a database is only
 * contacted when a tool first uses it.
 */
public final class ReadEasyToolProvider implements ToolProvider, AutoCloseable {

    private record Definition(ToolConfig config, ToolPolicy policy, ReadEasyQuery query, QueryTemplate template) {}

    private final ReadEasyProperties props;
    private final UnaryOperator<String> env;
    private final List<Definition> definitions = new ArrayList<>();
    private final Map<String, HikariDataSource> pools = new ConcurrentHashMap<>();

    /**
     * @param home        folder that query files without a "file:" or "classpath:" prefix are relative to
     * @param platformUrl the platform's own database, which tools may not read; null when there is none
     * @param env         looks up environment variables
     */
    public ReadEasyToolProvider(ReadEasyProperties props, ResourceLoader resources, Path home, String platformUrl, UnaryOperator<String> env) {
        this.props = props;
        this.env = env;
        props.connections().forEach((name, c) -> check(name, c, platformUrl));
        Map<String, JsonNode> queries = load(props.queryFiles(), resources, home);
        Set<String> names = new HashSet<>();
        for (ToolConfig t : props.tools()) {
            if (t.name() == null || !t.name().matches("[a-z][a-z0-9_]{1,40}")) throw new IllegalArgumentException("read-easy tool name must be lowercase snake_case: " + t.name());
            if (!names.add(t.name())) throw new IllegalArgumentException("two read-easy tools are named " + t.name());
            try {
                definitions.add(define(t, queries));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("read-easy tool " + t.name() + ": " + e.getMessage(), e);
            }
        }
    }

    @Override
    public List<Tool> tools(String tenant) {
        List<Tool> out = new ArrayList<>();
        for (Definition d : definitions) {
            if (!d.config().allows(tenant)) continue;
            out.add(new ReadEasyTool(d.policy(), d.query(), d.template(), () -> reader(d), d.config().maxRowsOrDefault(), tenant));
        }
        return out;
    }

    @Override
    public void close() {
        pools.values().forEach(HikariDataSource::close);
    }

    // ---- configuration --------------------------------------------------------------------------------

    private static void check(String name, Connection c, String platformUrl) {
        String at = "read-easy connection " + name + ": ";
        if (c.url() == null || !c.url().startsWith("jdbc:")) throw new IllegalArgumentException(at + "url must be a JDBC URL");
        if (c.url().matches("(?i).*[?&;]password=.*")) throw new IllegalArgumentException(at + "put the password in an environment variable and name it in password-env");
        if (c.passwordEnv() != null && !c.passwordEnv().matches("[A-Z][A-Z0-9_]{1,100}")) throw new IllegalArgumentException(at + "password-env must name an environment variable, such as CRM_DB_PASSWORD");
        if (platformUrl != null && database(platformUrl).equals(database(c.url()))) throw new IllegalArgumentException(at + "agents cannot read the platform's own database");
        if (c.tenantSetting() != null && !c.url().startsWith("jdbc:postgresql:")) throw new IllegalArgumentException(at + "tenant-setting needs PostgreSQL");
        if (c.tenantSetting() != null && !c.tenantSetting().matches("[a-z_][a-z0-9_]*\\.[a-z_][a-z0-9_]*")) throw new IllegalArgumentException(at + "tenant-setting must look like app.tenant_id");
    }

    private static String database(String url) {
        return url.split("[?;]", 2)[0].toLowerCase();
    }

    private static Map<String, JsonNode> load(Map<String, List<String>> files, ResourceLoader resources, Path home) {
        Map<String, JsonNode> out = new HashMap<>();
        files.forEach((namespace, paths) -> paths.forEach(path -> {
            Resource r = path.startsWith("file:") || path.startsWith("classpath:") ? resources.getResource(path)
                    : new FileSystemResource(home.resolve(path));
            try {
                ReadEasyQuery.file(path, r.getContentAsString(StandardCharsets.UTF_8)).forEach((name, q) -> {
                    if (out.putIfAbsent(namespace + "." + name, q) != null) throw new IllegalArgumentException("query " + namespace + "." + name + " is defined twice");
                });
            } catch (IOException e) {
                throw new IllegalArgumentException("cannot read the Read-Easy query file " + path, e);
            }
        }));
        return out;
    }

    private Definition define(ToolConfig t, Map<String, JsonNode> queries) {
        if (t.description() == null || t.description().isBlank()) throw new IllegalArgumentException("description is required: the model decides from it when to use the tool");
        JsonNode raw = queries.get(t.query());
        if (raw == null) throw new IllegalArgumentException("no query " + t.query() + " in the query files");
        ReadEasyQuery q = ReadEasyQuery.parse(t.query(), raw);
        Connection c = props.connections().get(q.readerId());
        if (c == null) throw new IllegalArgumentException("the query reads from '" + q.readerId() + "', which is not a configured connection");
        checkTenants(t, q, c);

        Map<String, ArgType> types = new LinkedHashMap<>();
        Set<String> allowedInSql = new HashSet<>();
        for (String name : t.args().keySet()) {
            if (!q.params().containsKey(name)) throw new IllegalArgumentException("args." + name + " is not a parameter of " + t.query());
        }
        q.params().forEach((name, p) -> {
            Arg a = t.args().get(name);
            types.put(name, a == null || a.type() == null ? p.type() : ArgType.of(a.type()));
            if (a != null) allowedInSql.addAll(a.values());
        });
        ToolPolicy policy = new ToolPolicy(t.name(), t.description(), SideEffect.READ, schema(t, q, types), Boolean.TRUE.equals(t.resultTrusted()),
                Boolean.TRUE.equals(t.requiresApproval()), t.maxCalls() == null ? 10 : t.maxCalls(), t.scopes());
        return new Definition(t, policy, q, new QueryTemplate(q.id(), q.raw(), types, allowedInSql));
    }

    /** Several tenants on one query need something that separates their rows, or an explicit statement that nothing has to. */
    private static void checkTenants(ToolConfig t, ReadEasyQuery q, Connection c) {
        if (t.tenants().isEmpty()) throw new IllegalArgumentException("tenants is required: list who may use it, or \"*\" for everyone");
        boolean several = t.tenants().contains("*") || t.tenants().size() > 1;
        if (several && !Boolean.TRUE.equals(t.sharedData()) && c.tenantSetting() == null && !q.raw().contains("request.tenantId")) {
            throw new IllegalArgumentException("several tenants would see the same rows. Filter on ${request.tenantId} in the query, set tenant-setting "
                    + "on the connection for row-level security, or set shared-data: true if that is intended");
        }
    }

    private static JsonNode schema(ToolConfig t, ReadEasyQuery q, Map<String, ArgType> types) {
        ObjectNode root = Json.object().put("type", "object").put("additionalProperties", false);
        ObjectNode properties = root.putObject("properties");
        var required = root.putArray("required");
        q.params().forEach((name, p) -> {
            ArgType type = types.get(name);
            Arg a = t.args().get(name);
            ObjectNode s = properties.putObject(name).put("type", type.json);
            if (a != null && a.description() != null) s.put("description", a.description());
            else if (type == ArgType.DATE) s.put("description", "A date such as 2026-01-31, or a time such as 2026-01-31T10:00:00Z");
            ObjectNode one = s;
            if (type == ArgType.ARRAY) {
                s.put("minItems", 1).put("maxItems", 100);
                one = s.putObject("items");
                one.putArray("type").add("string").add("number");
            }
            if (type.json.equals("string") || type == ArgType.ARRAY) one.put("maxLength", 500);
            if (p.pattern() != null && type.json.equals("string")) one.put("pattern", "^(?:" + p.pattern() + ")$");
            if (a != null && !a.values().isEmpty()) {
                var values = one.putArray("enum");
                a.values().forEach(v -> values.add(type == ArgType.INTEGER || type == ArgType.NUMBER ? Json.parse(v) : Json.text(v)));
            }
            if (p.defaultValue() != null) s.set("default", p.defaultValue());
            else if (p.required()) required.add(name);
        });
        return root;
    }

    // ---- databases ------------------------------------------------------------------------------------

    private JdbcGeneralReader reader(Definition d) {
        Connection c = props.connections().get(d.query().readerId());
        // One row more than the limit shows whether there were more.
        var source = new ReadOnlyDataSource(pools.computeIfAbsent(d.query().readerId(), this::open), d.config().timeoutOrDefault(), d.config().maxRowsOrDefault() + 1);
        return c.tenantSetting() == null ? new JdbcGeneralReader(source) : new JdbcGeneralReader(source, c.tenantSetting());
    }

    private HikariDataSource open(String name) {
        Connection c = props.connections().get(name);
        HikariConfig h = new HikariConfig();
        h.setPoolName("read-easy-" + name);
        h.setJdbcUrl(c.url());
        h.setUsername(c.username());
        if (c.passwordEnv() != null) {
            String password = env.apply(c.passwordEnv());
            if (password == null) throw new IllegalStateException("environment variable " + c.passwordEnv() + " is not set");
            h.setPassword(password);
        }
        h.setAutoCommit(false);
        h.setReadOnly(true);
        h.setMaximumPoolSize(c.poolSizeOrDefault());
        h.setMinimumIdle(0);
        h.setConnectionTimeout(10_000);
        h.setInitializationFailTimeout(-1);
        return new HikariDataSource(h);
    }
}
