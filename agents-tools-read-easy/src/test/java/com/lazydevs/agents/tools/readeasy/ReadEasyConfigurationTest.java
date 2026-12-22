package com.lazydevs.agents.tools.readeasy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.DefaultResourceLoader;

import com.lazydevs.agents.api.tool.ToolProvider;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.tools.readeasy.ReadEasyProperties.Arg;
import com.lazydevs.agents.tools.readeasy.ReadEasyProperties.Connection;
import com.lazydevs.agents.tools.readeasy.ReadEasyProperties.ToolConfig;
import lazydevs.readeasy.registry.QueryRegistry;

/** Unsafe or mistaken configuration stops startup with a message that says what to change. */
class ReadEasyConfigurationTest {

    static final Connection H2 = new Connection("jdbc:h2:mem:cfg", "sa", null, null, null);

    static ReadEasyToolProvider build(Connection c, ToolConfig t) {
        return new ReadEasyToolProvider(new ReadEasyProperties(Map.of("shop", c), Map.of("orders", List.of("classpath:orders.yaml")), List.of(t)),
                new DefaultResourceLoader(), Path.of("."), "jdbc:h2:mem:platform;MODE=PostgreSQL", k -> null);
    }

    static ToolConfig tool(String query, Set<String> tenants, Boolean shared, Map<String, Arg> args) {
        return new ToolConfig("t1", "A tool", query, tenants, shared, args, null, null, null, null, null, null);
    }

    static void refused(Connection c, ToolConfig t, String message) {
        assertThatThrownBy(() -> build(c, t)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(message);
    }

    @Test
    void refusesUnsafeTools() {
        refused(H2, tool("orders.everything", null, null, null), "tenants is required");
        refused(H2, tool("orders.everything", Set.of("*"), null, null), "several tenants would see the same rows");
        refused(H2, tool("orders.everything", Set.of("a", "b"), null, null), "several tenants would see the same rows");
        refused(H2, tool("orders.withTransformer", Set.of("a"), null, null), "rowTransformer is not supported");
        refused(H2, tool("orders.nope", Set.of("a"), null, null), "no query orders.nope");
        refused(H2, tool("orders.byCustomer", Set.of("a"), null, Map.of("nope", new Arg(null, null, null))), "args.nope is not a parameter");
        build(H2, tool("orders.everything", Set.of("*"), true, null)).close();
        build(H2, tool("orders.byCustomer", Set.of("*"), null, null)).close();
    }

    @Test
    void refusesUnsafeConnections() {
        ToolConfig ok = tool("orders.everything", Set.of("a"), null, null);
        refused(new Connection("jdbc:h2:mem:platform", "sa", null, null, null), ok, "platform's own database");
        refused(new Connection("jdbc:postgresql://db/x?user=a&password=secret", null, null, null, null), ok, "environment variable");
        refused(new Connection("jdbc:h2:mem:x", "sa", "hunter2", null, null), ok, "password-env must name");
        refused(new Connection("jdbc:h2:mem:x", "sa", null, "app.tenant_id", null), ok, "needs PostgreSQL");
    }

    @Test
    void refusesTemplatesThatSwitchEscapingOff() {
        for (String raw : List.of("${x?no_esc}", "<#noautoesc>${x}</#noautoesc>", "<#include 'a'>", "${x?interpret}", "<#ftl output_format='HTML'>")) {
            assertThatThrownBy(() -> new QueryTemplate("q", raw, Map.of(), Set.of())).hasMessageContaining("is not allowed");
        }
    }

    @Test
    void theModelSeesAStrictSchema() {
        var p = build(H2, tool("orders.search", Set.of("a"), null, Map.of("orderBy", new Arg("Sort order", null, List.of("id", "total")))));
        var schema = p.tools("a").getFirst().policy().argsSchema();
        assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(Json.write(schema.at("/properties/orderBy/enum"))).isEqualTo("[\"id\",\"total\"]");
        assertThat(schema.at("/properties/minTotal/type").asString()).isEqualTo("number");
        p.close();
    }

    @Test
    void aMissingPasswordVariableFailsTheCallWithoutNamingItToTheModel() {
        var p = build(new Connection("jdbc:h2:mem:x", "sa", "NOT_SET_ANYWHERE", null, null), tool("orders.everything", Set.of("a"), null, null));
        assertThatThrownBy(() -> p.tools("a").getFirst().call(Json.object())).hasMessage("the lookup failed. Its details are in the server log");
        p.close();
    }

    /** The files stay ordinary Read-Easy files: Read-Easy's own registry accepts the one these tests use. */
    @Test
    void readEasyLoadsTheSameFile() throws Exception {
        var registry = new QueryRegistry(null);
        String yaml = new ClassPathResource("orders.yaml").getContentAsString(StandardCharsets.UTF_8);
        assertThat(registry.register("orders", "orders.yaml", yaml)).isEqualTo(ReadEasyQuery.file("orders.yaml", yaml).size());
        assertThat(registry.get("orders.byCustomer").getReaderId()).isEqualTo("shop");
    }

    @Test
    void autoConfigurationOffersNothingUntilConfiguredAndReadsYamlNames(@TempDir Path home) throws Exception {
        var runner = new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(ReadEasyToolsAutoConfiguration.class))
                .withPropertyValues("agents.home=" + home);
        runner.run(c -> assertThat(c.getBean(ToolProvider.class).tools("default")).isEmpty());
        Files.writeString(home.resolve("q.yaml"), "queries:\n  one:\n    raw: '{\"nativeSQL\": \"SELECT 1 AS n\"}'\n");
        runner.withPropertyValues("agents.read-easy.connections.default.url=jdbc:h2:mem:auto", "agents.read-easy.query-files.misc[0]=q.yaml",
                "agents.read-easy.tools[0].name=one", "agents.read-easy.tools[0].description=Returns one", "agents.read-easy.tools[0].query=misc.one",
                "agents.read-easy.tools[0].tenants=default", "agents.read-easy.tools[0].max-rows=5").run(c -> {
                    var tools = c.getBean(ToolProvider.class).tools("default");
                    assertThat(tools).singleElement().satisfies(t -> assertThat(t.call(Json.object()).at("/rows/0/N").asInt()).isEqualTo(1));
                    assertThat(c.getBean(ToolProvider.class).tools("other")).isEmpty();
                });
    }
}
