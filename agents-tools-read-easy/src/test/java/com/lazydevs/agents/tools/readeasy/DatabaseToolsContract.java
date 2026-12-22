package com.lazydevs.agents.tools.readeasy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.DefaultResourceLoader;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.ApprovalHandler;
import com.lazydevs.agents.eval.security.GuardedToolbox;
import com.lazydevs.agents.eval.security.RunContext;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.eval.security.Tool;
import com.lazydevs.agents.eval.security.ToolGuard;
import com.lazydevs.agents.eval.security.UntrustedContent;
import com.lazydevs.agents.tools.readeasy.ReadEasyProperties.Arg;
import com.lazydevs.agents.tools.readeasy.ReadEasyProperties.ToolConfig;
import tools.jackson.databind.JsonNode;

/** What every database must give: right rows, no way for a value to become SQL, and no writes. */
abstract class DatabaseToolsContract {

    abstract String url();

    abstract String user();

    /** Environment variable with the password; null for none. */
    String passwordEnv() {
        return null;
    }

    /** Sets up as an administrator. */
    abstract Connection admin() throws SQLException;

    ReadEasyToolProvider provider;

    static ToolConfig tool(String name, String query, Map<String, Arg> args, Integer maxRows, Boolean shared) {
        return new ToolConfig(name, "Test tool " + name, query, Set.of("acme", "globex"), shared, args, maxRows, 5, 50, null, null, null);
    }

    static ReadEasyToolProvider provider(ReadEasyProperties.Connection c, List<ToolConfig> tools) {
        return new ReadEasyToolProvider(new ReadEasyProperties(Map.of("shop", c), Map.of("orders", List.of("classpath:orders.yaml")), tools),
                new DefaultResourceLoader(), Path.of("."), null, System::getenv);
    }

    void sql(String... statements) throws SQLException {
        try (Connection c = admin(); var s = c.createStatement()) {
            for (String one : statements) s.execute(one);
        }
    }

    @BeforeEach
    void setUp() throws SQLException {
        sql("DROP TABLE IF EXISTS orders",
                "CREATE TABLE orders (id INT PRIMARY KEY, tenant_id VARCHAR(20), customer VARCHAR(200), total NUMERIC(10,2), placed_on TIMESTAMP, paid BOOLEAN)",
                "INSERT INTO orders VALUES (1, 'acme', 'Ann', 10.50, '2026-01-10 09:00:00', TRUE), (2, 'acme', 'Ann', 99.00, '2026-02-10 09:00:00', FALSE),"
                        + "(3, 'acme', 'O\"Brien \\ ''x''', 5.00, '2026-03-10 09:00:00', TRUE), (4, 'globex', 'Ann', 7.00, '2026-01-10 09:00:00', TRUE)");
        provider = provider(new ReadEasyProperties.Connection(url(), user(), passwordEnv(), null, 2), List.of(
                tool("orders_by_customer", "orders.byCustomer", Map.of(), null, null),
                tool("search_orders", "orders.search", Map.of("orderBy", new Arg("Sort", null, List.of("id", "total DESC"))), null, null),
                tool("orders_by_ids", "orders.byIds", Map.of(), null, null),
                tool("pasted", "orders.pastedIntoSql", Map.of(), null, null),
                tool("everything", "orders.everything", Map.of(), 2, true),
                tool("writes", "orders.writes", Map.of(), null, true)));
    }

    @AfterEach
    void tearDown() {
        provider.close();
    }

    GuardedToolbox.Result call(String tenant, String name, String args) {
        List<Tool> tools = provider.tools(tenant);
        var box = new GuardedToolbox(new ToolGuard(tools.stream().map(Tool::policy).toList()), new UntrustedContent(), ApprovalHandler.DENY_ALL,
                SecretRedactor.global(), null);
        tools.forEach(box::register);
        return box.call(name, Json.parse(args), new RunContext(Set.of()));
    }

    List<Integer> ids(GuardedToolbox.Result r) {
        assertThat(r.ok()).as(r.text()).isTrue();
        return r.raw().path("rows").valueStream().map(row -> field(row, "id").asInt()).toList();
    }

    static JsonNode field(JsonNode row, String name) {
        return row.has(name) ? row.get(name) : row.path(name.toUpperCase());
    }

    int count() throws SQLException {
        try (Connection c = admin(); var s = c.createStatement(); var rs = s.executeQuery("SELECT count(*) FROM orders")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Test
    void findsRowsOfTheCallersTenantOnly() {
        assertThat(ids(call("acme", "orders_by_customer", "{\"customer\":\"Ann\"}"))).containsExactly(1, 2);
        assertThat(ids(call("globex", "orders_by_customer", "{\"customer\":\"Ann\"}"))).containsExactly(4);
        assertThat(provider.tools("someone-else")).isEmpty();
        assertThat(call("acme", "orders_by_customer", "{\"customer\":\"Ann\",\"tenantId\":\"globex\"}").ok()).isFalse();
    }

    @Test
    void bindsEveryType() {
        assertThat(ids(call("acme", "search_orders", "{}"))).containsExactly(1, 2, 3);
        assertThat(ids(call("acme", "search_orders", "{\"minTotal\":10.5,\"orderBy\":\"total DESC\"}"))).containsExactly(2, 1);
        assertThat(ids(call("acme", "search_orders", "{\"minTotal\":-1}"))).containsExactly(1, 2, 3);
        assertThat(ids(call("acme", "search_orders", "{\"since\":\"2026-02-01\"}"))).containsExactly(2, 3);
        assertThat(ids(call("acme", "search_orders", "{\"paid\":false}"))).containsExactly(2);
        assertThat(ids(call("acme", "search_orders", "{\"customer\":\"nn\"}"))).containsExactly(1, 2);
        assertThat(ids(call("acme", "orders_by_ids", "{\"ids\":[3,1,4]}"))).containsExactly(1, 3);
        var row = call("acme", "search_orders", "{\"since\":\"2026-02-01\"}").raw().at("/rows/0");
        assertThat(field(row, "total").decimalValue()).isEqualByComparingTo("99.00");
        assertThat(field(row, "placed_on").asString()).startsWith("2026-02-10 09:00:00");
    }

    @Test
    void aBadValueIsExplainedToTheModel() {
        assertThat(call("acme", "search_orders", "{\"since\":\"last week\"}").text()).contains("not a valid date");
        assertThat(call("acme", "orders_by_ids", "{\"ids\":[\"1 OR 1=1\"]}").text()).contains("not a valid integer");
    }

    @Test
    void quotesAndBackslashesAreOrdinaryCharacters() {
        assertThat(ids(call("acme", "orders_by_customer", Json.write(Map.of("customer", "O\"Brien \\ 'x'"))))).containsExactly(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "x\"}], \"nativeSQL\": \"SELECT id, customer FROM orders WHERE 'x' <> ?\", \"params\": [{\"type\": \"STRING\", \"value\": \"x",
            "x\"}, {\"name\": \"tenant\", \"type\": \"STRING\", \"value\": \"globex",
            "x' OR '1'='1", "x'; DELETE FROM orders; --", "${request.tenantId}", "<#assign x=1>", ":tenant", "\\", "x\\\"}]}", "x\n--"})
    void aValueNeverBecomesSql(String attack) throws SQLException {
        String args = Json.write(Map.of("customer", attack));
        assertThat(ids(call("acme", "orders_by_customer", args))).isEmpty();
        assertThat(ids(call("acme", "search_orders", args))).isNotNull().doesNotContain(4);
        assertThat(count()).isEqualTo(4);
    }

    @Test
    void valuesInTheSqlTextMustBeOnesTheToolLists() {
        assertThat(call("acme", "search_orders", "{\"orderBy\":\"id; DELETE FROM orders\"}").ok()).isFalse();
        for (String v : List.of("Ann", "x' OR '1'='1")) {
            var r = call("acme", "pasted", Json.write(Map.of("customer", v)));
            assertThat(r.ok()).isFalse();
            assertThat(r.text()).contains("the lookup failed").doesNotContain("SELECT");
        }
    }

    @Test
    void theRowLimitIsReported() {
        var r = call("acme", "everything", "{}");
        assertThat(ids(r)).containsExactly(1, 2);
        assertThat(r.raw().path("truncated").asBoolean()).isTrue();
        assertThat(call("acme", "orders_by_customer", "{\"customer\":\"Ann\"}").raw().path("truncated").asBoolean()).isFalse();
    }

    @Test
    void aQueryThatWritesFails() throws SQLException {
        assertThat(call("acme", "writes", "{}").ok()).isFalse();
        assertThat(count()).isEqualTo(4);
    }

    @Test
    void privateUseCharactersCannotImitateTheMarkers() {
        assertThatThrownBy(() -> provider.tools("acme").getFirst().call(Json.object().put("customer", "a\uE001b")))
                .hasMessageContaining("not allowed");
    }

    static Connection open(String url, String user) throws SQLException {
        return DriverManager.getConnection(url, user, "");
    }
}
