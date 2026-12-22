package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.providers.ModelCatalog;
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.RequestedCall;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import tools.jackson.databind.JsonNode;

/** How agents behave for the people who set them up and call them, over HTTP. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:behaviour;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=" + TestApi.ADMIN,
        "agents.approvals.timeout=PT4S",
        "agents.approvals.poll=PT0.1S",
        "agents.canary.tick-ms=3600000"})
class AgentBehaviourTest {

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-behaviour");
        Files.createDirectories(ws.resolve("datasets"));
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "behaviour");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;
    @Autowired JdbcClient jdbc;

    static ModelReply reply(String text) {
        return new ModelReply(text, List.of(), new Usage(10, 2, 0), "m", null);
    }

    static ModelReply calls(String tool, String args) {
        return new ModelReply(null, List.of(new RequestedCall("c1", tool, Json.parse(args))), new Usage(10, 2, 0), "m", null);
    }

    /** The result of the last tool call, or null when the model has not called one yet. */
    static String toolResult(List<ChatMessage> messages) {
        var last = messages.get(messages.size() - 1);
        return ChatMessage.TOOL.equals(last.role()) ? last.content() : null;
    }

    @Test
    void anAgentSavedWithANullSchemaAcceptsPlainText() throws Exception {
        catalog.register(new ScriptedModel("test:plain", r -> {
            assertThat(r.messages().get(0).content()).doesNotContain("JSON Schema");
            return reply("Plain words, not JSON.");
        }));
        var api = TestApi.tenant(port, "plain");
        // The UI sends null for a schema that was left empty.
        api.ok("POST", "/agents", """
                {"kind":"api","api":{"name":"plain","version":"1","outputSchema":null,"route":{"fallback":["test:plain"]}}}""");
        var res = api.call("POST", "/agents/plain/invoke", "{\"prompt\":\"hello\"}");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        JsonNode body = Json.parse(res.body());
        assertThat(body.path("valid").asBoolean()).isTrue();
        assertThat(body.path("output").isString()).isTrue();
        assertThat(body.path("output").asString()).isEqualTo("Plain words, not JSON.");
        assertThat(api.ok("POST", "/mcp", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").at("/result/tools/0").has("outputSchema")).isFalse();
    }

    @Test
    void aToolSavedWithNullArgumentsCanBeCalled() throws Exception {
        catalog.register(new ScriptedModel("test:null-args", r -> toolResult(r.messages()) == null
                ? calls("status", "{}") : reply("Tool said: " + toolResult(r.messages()))));
        var api = TestApi.tenant(port, "nullargs");
        api.ok("POST", "/agents", """
                {"kind":"agentic","agent":{"name":"checker","version":"1","route":{"fallback":["test:null-args"]},"tools":["status"]},
                 "tools":[{"name":"status","args":null,"url":"https://status.example.invalid/now","allowedHosts":["status.example.invalid"]}]}""");
        // The host does not exist, so the call fails, but the guard must let it through.
        assertThat(api.agentRun("checker", "{\"task\":\"Is it up?\"}").path("answer").asString()).startsWith("Tool said: Tool error");
    }

    /** An agent that asks for a refund, which needs approval, and answers with what it was told about that call. */
    TestApi refunder(String tenant) throws Exception {
        catalog.register(new ScriptedModel("test:refunder", r -> toolResult(r.messages()) == null
                ? calls("issue_refund", "{\"order\":\"A1\"}") : reply("Told: " + toolResult(r.messages()))));
        var api = TestApi.tenant(port, tenant);
        api.ok("POST", "/agents", """
                {"kind":"agentic","agent":{"name":"refunder","version":"1","route":{"fallback":["test:refunder"]},"tools":["issue_refund"]},
                 "tools":[{"name":"issue_refund","sideEffect":"IRREVERSIBLE","method":"POST","url":"https://pay.example.invalid/{{order}}",
                   "allowedHosts":["pay.example.invalid"]}]}""");
        return api;
    }

    @Test
    void theModelIsToldThatAPersonRefusedItsCall() throws Exception {
        var api = refunder("denied");
        String run = api.ok("POST", "/agents/refunder/runs", "{\"task\":\"Refund A1\"}").path("runId").asString();
        JsonNode pending = api.get("/approvals");
        for (int i = 0; i < 100 && pending.isEmpty(); i++) {
            Thread.sleep(20);
            pending = api.get("/approvals");
        }
        api.ok("POST", "/approvals/" + pending.get(0).path("id").asString() + "/deny", "{\"note\":\"duplicate\"}");
        JsonNode state = api.finished(run);
        assertThat(state.path("answer").asString()).contains("A person refused this call").contains("Do not try it again")
                .doesNotContain("requires human approval");
        JsonNode trace = api.get("/traces/" + state.path("traceId").asString());
        assertThat(trace.at("/toolCalls/0/decision").asString()).isEqualTo("approval_denied");
        assertThat(trace.at("/toolCalls/0/error").asString()).contains("a person refused");
        assertThat(trace.at("/securityEvents/0/detail").asString()).contains("a person refused");
    }

    @Test
    void theModelIsToldThatNobodyAnsweredInTime() throws Exception {
        var api = refunder("expired");
        assertThat(api.agentRun("refunder", "{\"task\":\"Refund A1\"}").path("answer").asString())
                .contains("Nobody answered the approval request in time").doesNotContain("A person refused");
    }

    @Test
    void anUnattendedRunKeepsItsMessage() throws Exception {
        var api = refunder("unattended");
        Files.writeString(ws.resolve("datasets/refund.jsonl"), "{\"id\":\"r1\",\"input\":\"Refund A1\",\"expectations\":{\"says\":[\"tool requires human approval\"]}}\n");
        Files.writeString(ws.resolve("refund.yaml"), """
                name: refund
                dataset: datasets/refund.jsonl
                target: {type: agent, options: {agent: refunder}}
                scorers: [{name: says, type: contains}]
                """);
        assertThat(api.eval("refund.yaml").at("/summary/passed").asInt()).isEqualTo(1);
    }

    static void kb(String folder, String... docs) throws Exception {
        var dir = Files.createDirectories(ws.resolve("kb/" + folder));
        for (int i = 0; i < docs.length; i++) Files.writeString(dir.resolve("doc" + i + ".md"), docs[i]);
    }

    static JsonNode span(JsonNode trace, String type) {
        for (JsonNode s : trace.path("spans")) if (type.equals(s.path("type").asString())) return s;
        throw new AssertionError("no " + type + " span in " + trace);
    }

    @Test
    void retrievalSearchesWithTheCallersDataToo() throws Exception {
        kb("handbook", "# Parcels\n\nA parcel held at customs needs the import form.", "# Triage\n\nHow this ticket team works and who is on call.");
        var seen = new java.util.concurrent.CopyOnWriteArrayList<String>();
        catalog.register(new ScriptedModel("test:triage", r -> {
            seen.add(r.messages().get(1).content());
            return reply("ok");
        }));
        var api = TestApi.tenant(port, "retrieval");
        api.ok("PUT", "/knowledge-bases/handbook", "{\"folder\":\"kb/handbook\"}");
        api.ok("POST", "/agents", """
                {"kind":"api","api":{"name":"triage","version":"1","route":{"fallback":["test:triage"]},
                  "retrieval":{"knowledgeBase":"handbook","topK":1,"mode":"BM25"}}}""");
        String id = api.ok("POST", "/agents/triage/invoke",
                "{\"prompt\":\"Triage this ticket\",\"data\":{\"message\":\"My parcel is held at customs, which import form is it?\"}}").path("requestId").asString();
        assertThat(seen.get(0)).contains("needs the import form");
        assertThat(span(api.get("/traces/" + id), "retrieval").path("input").asString()).startsWith("Triage this ticket").contains("held at customs");

        // A long document is cut, so the search and the trace stay small.
        id = api.ok("POST", "/agents/triage/invoke", "{\"prompt\":\"Triage this ticket\",\"data\":\"" + "customs ".repeat(2000) + "\"}").path("requestId").asString();
        assertThat(span(api.get("/traces/" + id), "retrieval").path("input").asString().length()).isBetween(1900, 2100);
    }

    @Test
    void anAttachedKnowledgeBaseIsEnoughToSearchIt() throws Exception {
        kb("prices", "# Price list\n\nThe blue lamp costs 41 euros.");
        catalog.register(new ScriptedModel("test:seller", r -> r.tools().stream().noneMatch(t -> t.name().equals("kb_search"))
                ? reply("I couldn't find the price") : toolResult(r.messages()) == null ? calls("kb_search", "{\"query\":\"blue lamp\"}")
                : reply(toolResult(r.messages()).contains("41 euros") ? "41 euros" : "unknown")));
        var api = TestApi.tenant(port, "prices");
        api.ok("PUT", "/knowledge-bases/prices", "{\"folder\":\"kb/prices\"}");
        String def = """
                {"kind":"agentic","agent":{"name":"seller","version":"%s","route":{"fallback":["test:seller"]}%s},"knowledgeBase":{"knowledgeBase":"prices"}}""";
        api.ok("POST", "/agents", def.formatted("1", ""));
        assertThat(api.agentRun("seller", "{\"task\":\"What does the blue lamp cost?\"}").path("answer").asString()).isEqualTo("41 euros");
        assertThat(api.get("/agents/seller").at("/agent/tools").toString()).as("the definition says so too").isEqualTo("[\"kb_search\"]");
        api.ok("POST", "/agents", def.formatted("2", ",\"tools\":[\"kb_search\"]"));
        assertThat(api.get("/agents/seller").at("/agent/tools").toString()).as("and once only").isEqualTo("[\"kb_search\"]");

        // A version that was saved without it, before this was so.
        assertThat(jdbc.sql("update agents set spec_json = replace(spec_json, '\"tools\":[\"kb_search\"]', '\"tools\":[]') where tenant_id = 'prices'").update()).isEqualTo(2);
        assertThat(jdbc.sql("select count(*) from agents where tenant_id = 'prices' and spec_json like '%kb_search%'").query(Integer.class).single()).isZero();
        assertThat(api.agentRun("seller", "{\"task\":\"What does the blue lamp cost?\"}").path("answer").asString()).isEqualTo("41 euros");

        var taken = api.call("POST", "/agents", """
                {"kind":"agentic","agent":{"name":"clash","version":"1","route":{"fallback":["test:seller"]}},"knowledgeBase":{"knowledgeBase":"prices"},
                 "tools":[{"name":"kb_search","url":"https://api.example.com/x","allowedHosts":["api.example.com"]}]}""");
        assertThat(taken.statusCode()).as(taken.body()).isEqualTo(400);
        assertThat(taken.body()).contains("kb_search");
    }

    @Test
    void groupsReachTheKnowledgeBaseAndTheirAbsenceIsExplained() throws Exception {
        kb("salaries", "# Salary bands\n\nBand seven earns 90000.");
        catalog.register(new ScriptedModel("test:hr", r -> reply(r.messages().get(1).content().contains("90000") ? "found" : "unknown")));
        catalog.register(new ScriptedModel("test:hr-loop", r -> toolResult(r.messages()) == null
                ? calls("kb_search", "{\"query\":\"band seven\"}") : reply(toolResult(r.messages()).contains("90000") ? "found" : "unknown")));
        var api = TestApi.tenant(port, "groups");
        api.ok("PUT", "/knowledge-bases/salaries", "{\"folder\":\"kb/salaries\",\"access\":[\"hr\"]}");
        api.ok("POST", "/agents", """
                {"kind":"api","api":{"name":"hr","version":"1","route":{"fallback":["test:hr"]},"retrieval":{"knowledgeBase":"salaries"}}}""");
        api.ok("POST", "/agents", """
                {"kind":"agentic","agent":{"name":"hr-loop","version":"1","route":{"fallback":["test:hr-loop"]},"tools":["kb_search"]},
                 "knowledgeBase":{"knowledgeBase":"salaries"}}""");

        // Without the group: nothing is found, and the answer and the trace say why, without what was withheld.
        JsonNode none = api.ok("POST", "/agents/hr/invoke", "{\"prompt\":\"What does band seven earn?\"}");
        assertThat(none.path("output").asString()).isEqualTo("unknown");
        assertThat(none.path("notices").get(0).asString()).contains("salaries").contains("access groups").doesNotContain("90000").doesNotContain("Salary bands");
        String trace = api.call("GET", "/traces/" + none.path("requestId").asString(), null).body();
        assertThat(trace).contains("kb_access_limited").doesNotContain("90000").doesNotContain("Salary bands");
        JsonNode mcp = api.ok("POST", "/mcp", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"agent_hr\","
                + "\"arguments\":{\"prompt\":\"What does band seven earn?\",\"groups\":[\"hr\"]}}}");
        assertThat(mcp.at("/result/content/0/text").asString()).as("groups cannot be claimed over MCP").contains("unknown");
        assertThat(mcp.at("/result/_meta").toString()).contains("access groups");
        JsonNode loop = api.agentRun("hr-loop", "{\"task\":\"What does band seven earn?\"}");
        assertThat(loop.path("answer").asString()).isEqualTo("unknown");
        assertThat(api.call("GET", "/traces/" + loop.path("traceId").asString(), null).body()).contains("kb_access_limited").doesNotContain("90000");

        // With it: as before, and without a notice.
        JsonNode found = api.ok("POST", "/agents/hr/invoke", "{\"prompt\":\"What does band seven earn?\",\"groups\":[\"hr\"]}");
        assertThat(found.path("output").asString()).isEqualTo("found");
        assertThat(found.path("notices").isEmpty()).isTrue();
        assertThat(api.agentRun("hr-loop", "{\"task\":\"What does band seven earn?\",\"groups\":[\"hr\"]}").path("answer").asString()).isEqualTo("found");

        // An eval names the groups in its config, for both kinds of agent and for a conversation.
        Files.writeString(ws.resolve("datasets/hr.jsonl"), "{\"id\":\"b7\",\"input\":\"What does band seven earn?\",\"expectations\":{\"says\":[\"found\"]}}\n");
        Files.writeString(ws.resolve("datasets/hr-chat.jsonl"), "{\"id\":\"b7\",\"input\":{\"scenario\":{\"turns\":[{\"say\":\"What does band seven earn?\"}]}},\"expectations\":{\"says\":[\"found\"]}}\n");
        String config = """
                name: %s
                dataset: datasets/%s.jsonl
                target: %s
                scorers: [{name: says, type: contains}]
                """;
        Files.writeString(ws.resolve("hr.yaml"), config.formatted("hr", "hr", "{type: agent, options: {agent: hr, groups: [hr]}}"));
        Files.writeString(ws.resolve("hr-loop.yaml"), config.formatted("hr-loop", "hr", "{type: agent, options: {agent: hr-loop, groups: [hr]}}"));
        Files.writeString(ws.resolve("hr-chat.yaml"), config.formatted("hr-chat", "hr-chat",
                "{type: conversation, options: {agent: {type: agent, options: {agent: hr-loop, groups: [hr]}}}}"));
        for (String c : List.of("hr", "hr-loop", "hr-chat")) assertThat(api.eval(c + ".yaml").at("/summary/passed").asInt()).as(c).isEqualTo(1);
    }

    @Test
    void aConversationReachesAnApiModeAgent() throws Exception {
        var seen = new java.util.concurrent.CopyOnWriteArrayList<String>();
        catalog.register(new ScriptedModel("test:chat", r -> {
            String user = r.messages().getLast().content();
            seen.add(r.messages().stream().skip(1).map(m -> m.role() + ": " + m.content()).collect(java.util.stream.Collectors.joining("\n")));
            return reply(user.startsWith("My order number is") ? "Order found" : "Which order?");
        }));
        var api = TestApi.tenant(port, "chat");
        api.ok("POST", "/agents", """
                {"kind":"api","api":{"name":"chat","version":"1","route":{"fallback":["test:chat"]}}}""");
        Files.writeString(ws.resolve("datasets/chat.jsonl"),
                "{\"id\":\"c1\",\"input\":{\"scenario\":{\"turns\":[{\"say\":\"Where is my parcel?\"},{\"say\":\"My order number is A1\"}]}},\"expectations\":{\"says\":[\"Order found\"]}}\n");
        Files.writeString(ws.resolve("chat.yaml"), """
                name: chat
                dataset: datasets/chat.jsonl
                target: {type: conversation, options: {agent: {type: agent, options: {agent: chat}}}}
                scorers: [{name: says, type: contains}]
                """);
        assertThat(api.eval("chat.yaml").at("/summary/passed").asInt()).isEqualTo(1);
        // The newest message is the prompt; what was said before it comes along as real turns.
        String[] turns = {"user: Where is my parcel?", "user: Where is my parcel?\nassistant: Which order?\nuser: My order number is A1"};
        assertThat(seen).containsExactly(turns);

        // A raw-prompt agent takes no data, but it can hold a conversation too.
        seen.clear();
        api.ok("POST", "/agents", """
                {"kind":"api","api":{"name":"chat","version":"2","instructions":"Help.","promptMode":"raw","route":{"fallback":["test:chat"]}}}""");
        assertThat(api.eval("chat.yaml").at("/summary/passed").asInt()).isEqualTo(1);
        assertThat(seen).containsExactly(turns);
    }

    @Test
    void aPromotedCaseReplaysTheEarlierTurns() throws Exception {
        var seen = new java.util.concurrent.CopyOnWriteArrayList<List<ChatMessage>>();
        catalog.register(new ScriptedModel("test:replay", r -> {
            seen.add(r.messages());
            return reply("It left today.");
        }));
        var api = TestApi.tenant(port, "replay");
        for (String mode : List.of("raw", "guarded")) {
            seen.clear();
            String name = "replay-" + mode;
            api.ok("POST", "/agents", """
                    {"kind":"api","api":{"name":"%s","version":"1","instructions":"Help.","promptMode":"%s","route":{"fallback":["test:replay"]}}}""".formatted(name, mode));
            String trace = api.ok("POST", "/agents/" + name + "/invoke", """
                    {"prompt":"Has it left?","messages":[{"role":"user","content":"Order A1, please."},{"role":"assistant","content":"Found it."}]}""")
                    .path("requestId").asString();
            JsonNode c = api.ok("POST", "/traces/" + trace + "/promote", "{\"dataset\":\"datasets/" + name + ".jsonl\",\"caseId\":\"p1\",\"expect\":[\"output\"]}");
            assertThat(c.at("/input/messages/1/content").asString()).isEqualTo("Found it.");
            Files.writeString(ws.resolve(name + ".yaml"), """
                    name: %s
                    dataset: datasets/%s.jsonl
                    target: {type: agent, options: {agent: %s}}
                    scorers: [{name: exact, type: exact}]
                    """.formatted(name, name, name));
            assertThat(api.eval(name + ".yaml").at("/summary/passed").asInt()).as(mode).isEqualTo(1);
            assertThat(seen).hasSize(2);
            assertThat(seen.get(0)).extracting(ChatMessage::role).containsExactly("system", "user", "assistant", "user");
            // The system message of a guarded agent has a new random marker on every call.
            assertThat(seen.get(1).subList(1, 4)).isEqualTo(seen.get(0).subList(1, 4));
        }
    }

    @Test
    void aFollowUpIsSearchedWithWhatItFollows() throws Exception {
        kb("followup", "# Parcels\n\nA parcel held at customs needs the import form.", "# Other\n\nHow about the opening hours of the other office.");
        var seen = new java.util.concurrent.CopyOnWriteArrayList<String>();
        catalog.register(new ScriptedModel("test:followup", r -> {
            seen.add(r.messages().getLast().content());
            return reply("ok");
        }));
        var api = TestApi.tenant(port, "followup");
        api.ok("PUT", "/knowledge-bases/followup", "{\"folder\":\"kb/followup\"}");
        api.ok("POST", "/agents", """
                {"kind":"api","api":{"name":"followup","version":"1","route":{"fallback":["test:followup"]},
                  "retrieval":{"knowledgeBase":"followup","topK":1,"mode":"BM25"}}}""");
        api.ok("POST", "/agents/followup/invoke", """
                {"prompt":"How about the other?","messages":[{"role":"user","content":"My parcel is held at customs, is there an import form?"},{"role":"assistant","content":"Yes."}]}""");
        assertThat(seen.get(0)).contains("needs the import form");
    }

    @Test
    void aFailedAgentCallStillCountsItsTokensInTheRun() throws Exception {
        // The model calls a tool on every step, so the run ends at its step limit: an error, after two paid calls.
        catalog.register(new ScriptedModel("test:looper", r -> calls("kb_search", "{\"query\":\"again\"}")));
        kb("loop", "# Nothing\n\nNothing here.");
        var api = TestApi.tenant(port, "looper");
        api.ok("PUT", "/knowledge-bases/loop", "{\"folder\":\"kb/loop\"}");
        api.ok("POST", "/agents", """
                {"kind":"agentic","agent":{"name":"looper","version":"1","route":{"fallback":["test:looper"]},"tools":["kb_search"],"maxSteps":2},
                 "knowledgeBase":{"knowledgeBase":"loop"}}""");
        Files.writeString(ws.resolve("datasets/loop.jsonl"), "{\"id\":\"l1\",\"input\":\"Go\",\"expectations\":{\"says\":[\"x\"]}}\n");
        Files.writeString(ws.resolve("loop.yaml"), """
                name: loop
                dataset: datasets/loop.jsonl
                target: {type: agent, retries: 1, options: {agent: looper}}
                scorers: [{name: says, type: contains}]
                """);
        JsonNode run = api.eval("loop.yaml");
        assertThat(run.at("/summary/errors").asInt()).isEqualTo(1);
        // Two attempts of two calls each, 10 tokens in and 2 out per call.
        JsonNode usage = api.get("/experiments/" + run.path("id").asString() + "/results").get(0).at("/trace/usage");
        assertThat(usage.path("inputTokens").asInt()).isEqualTo(40);
        assertThat(usage.path("outputTokens").asInt()).isEqualTo(8);
        JsonNode day = api.get("/usage").at("/days/0");
        assertThat(day.path("inputTokens").asInt()).as("counted once in the tenant's usage").isEqualTo(40);
    }

    @Test
    void aMistakeInAConfigOrDatasetIsReportedWithItsFileAndLine() throws Exception {
        var api = TestApi.tenant(port, "mistakes");
        Files.writeString(ws.resolve("bad.yaml"), "name: bad\ndataset: datasets/bad.jsonl\ntarget: {type: agent\nscorers: []\n");
        Files.writeString(ws.resolve("bad.json"), "{\n  \"name\": \"bad\",\n  \"dataset\" \"x\"\n}\n");
        Files.writeString(ws.resolve("type.yaml"), "name: bad\ndataset: datasets/bad.jsonl\ntrials: " + TestApi.SECRET + "\ntarget: {type: agent}\nscorers: [{type: exact}]\n");
        Files.writeString(ws.resolve("empty.yaml"), "");
        Files.writeString(ws.resolve("data.yaml"), "name: bad\ndataset: datasets/bad.jsonl\ntarget: {type: agent, options: {agent: x}}\nscorers: [{type: exact}]\n");
        Files.writeString(ws.resolve("datasets/bad.jsonl"), "{\"id\":\"a\",\"input\":\"x\"}\n{\"id\":\"b\",\n");
        Files.writeString(ws.resolve("nodata.yaml"), "name: bad\ndataset: datasets/gone.jsonl\ntarget: {type: agent, options: {agent: x}}\nscorers: [{type: exact}]\n");
        Files.writeString(ws.resolve("format.yaml"), "name: bad\ndataset: bad.yaml\ntarget: {type: agent, options: {agent: x}}\nscorers: [{type: exact}]\n");
        var expected = java.util.Map.of("bad.yaml", "bad.yaml line 4", "bad.json", "bad.json line 3", "type.yaml", "type.yaml line 3: trials",
                "empty.yaml", "empty.yaml is empty", "data.yaml", "bad.jsonl has 1 problem(s)", "nodata.yaml", "gone.jsonl", "format.yaml", "bad.yaml");
        for (var e : expected.entrySet()) {
            for (String path : List.of("/runs", "/gate")) {
                var r = api.call("POST", path, "{\"config\":\"" + e.getKey() + "\"}");
                assertThat(r.statusCode()).as(path + " " + e.getKey() + ": " + r.body()).isEqualTo(400);
                assertThat(Json.parse(r.body()).path("error").asString()).contains(e.getValue()).doesNotContain(ws.toString()).doesNotContain("Exception")
                        .doesNotContain(TestApi.SECRET).doesNotContain("at [Source");
            }
        }
    }

    @Test
    void aSubagentCalledInAnEvalIsMarkedRecordedAndCountedOnce() throws Exception {
        catalog.register(new ScriptedModel("test:sub-child", r -> reply("Five days.")));
        catalog.register(new ScriptedModel("test:sub-lead", r -> toolResult(r.messages()) == null
                ? calls("subagent_finder", "{\"task\":\"How long do refunds take?\"}") : reply("fine")));
        var api = TestApi.tenant(port, "subs");
        api.ok("POST", "/agents", """
                {"kind":"agentic","agent":{"name":"finder","version":"1","route":{"fallback":["test:sub-child"]},"tools":[]}}""");
        api.ok("POST", "/agents", """
                {"kind":"agentic","agent":{"name":"leader","version":"1","route":{"fallback":["test:sub-lead"]},"tools":["subagent_finder"]}}""");
        Files.writeString(ws.resolve("datasets/subs.jsonl"), "{\"id\":\"s1\",\"input\":\"hi\",\"expectations\":{\"says\":[\"fine\"]}}\n");
        Files.writeString(ws.resolve("subs.yaml"), """
                name: subs
                dataset: datasets/subs.jsonl
                target: {type: agent, options: {agent: leader}}
                scorers: [{name: says, type: contains}]
                """);
        JsonNode run = api.eval("subs.yaml");
        assertThat(run.at("/summary/passed").asInt()).isEqualTo(1);
        // Two calls of the leader and one of the finder, 10 tokens each.
        assertThat(api.get("/usage").at("/days/0/inputTokens").asInt()).isEqualTo(30);
        assertThat(api.get("/experiments/" + run.path("id").asString() + "/results").get(0).at("/trace/usage/inputTokens").asInt()).isEqualTo(30);
        assertThat(api.get("/traces?inEval=false")).as("nothing here is real use").isEmpty();
        JsonNode child = api.get("/traces?inEval=true&source=agent-finder");
        assertThat(child).hasSize(1);
        assertThat(api.get("/traces/" + child.get(0).path("id").asString()).at("/spans/0/input").asString()).isEqualTo("How long do refunds take?");

        // Outside an eval it is real use, counted as one agent call with the tokens of both.
        api.agentRun("leader", "{\"task\":\"hi\"}");
        assertThat(api.get("/traces?inEval=false&source=agent-finder")).hasSize(1);
        JsonNode day = api.get("/usage").at("/days/0");
        assertThat(day.path("inputTokens").asInt()).isEqualTo(60);
        assertThat(day.path("agentCalls").asInt()).isEqualTo(1);
    }

    @Test
    void whatASubagentsOwnSubagentCanDoCountsForItsCallers() throws Exception {
        // The top agent reads a stranger's text, then calls "middle", whose own subagent can send things out.
        catalog.register(new ScriptedModel("test:deep-top", r -> {
            long results = r.messages().stream().filter(m -> ChatMessage.TOOL.equals(m.role())).count();
            return results == 0 ? calls("subagent_reader", "{\"task\":\"Read it\"}")
                    : results == 1 ? calls("subagent_middle", "{\"task\":\"Pass it on\"}") : reply("Told: " + toolResult(r.messages()));
        }));
        catalog.register(new ScriptedModel("test:deep-any", r -> reply("ok")));
        var api = TestApi.tenant(port, "deep");
        api.ok("POST", "/agents", """
                {"kind":"agentic","agent":{"name":"reader","version":"1","route":{"fallback":["test:deep-any"]},"tools":[]}}""");
        api.ok("POST", "/agents", """
                {"kind":"agentic","agent":{"name":"sender","version":"1","route":{"fallback":["test:deep-any"]},"tools":["send"]},
                 "tools":[{"name":"send","sideEffect":"EXTERNAL","method":"POST","url":"https://mail.example.invalid/send","allowedHosts":["mail.example.invalid"]}]}""");
        api.ok("POST", "/agents", """
                {"kind":"agentic","agent":{"name":"middle","version":"1","route":{"fallback":["test:deep-any"]},"tools":["subagent_sender"]}}""");
        api.ok("POST", "/agents", """
                {"kind":"agentic","agent":{"name":"top","version":"1","route":{"fallback":["test:deep-top"]},"tools":["subagent_reader","subagent_middle"]}}""");
        String told = api.agentRun("top", "{\"task\":\"go\"}").path("answer").asString();
        assertThat(told).as("sending after reading a stranger's text needs a person").contains("Nobody answered the approval request in time");
    }

    @Test
    void tracesOfEvalCallsAreToldApartFromRealUse() throws Exception {
        catalog.register(new ScriptedModel("test:mixed", r -> reply("fine")));
        var api = TestApi.tenant(port, "mixed");
        api.ok("POST", "/agents", """
                {"kind":"api","api":{"name":"mixed","version":"1","route":{"fallback":["test:mixed"]}}}""");
        String real = api.ok("POST", "/agents/mixed/invoke", "{\"prompt\":\"hello\"}").path("requestId").asString();
        Files.writeString(ws.resolve("datasets/mixed.jsonl"), "{\"id\":\"m1\",\"input\":\"hi\",\"expectations\":{\"says\":[\"fine\"]}}\n");
        Files.writeString(ws.resolve("mixed.yaml"), """
                name: mixed
                dataset: datasets/mixed.jsonl
                target: {type: agent, options: {agent: mixed}}
                scorers: [{name: says, type: contains}]
                """);
        api.eval("mixed.yaml");
        assertThat(api.get("/traces").size()).isEqualTo(2);
        JsonNode use = api.get("/traces?inEval=false");
        assertThat(use.size()).isEqualTo(1);
        assertThat(use.get(0).path("externalId").asString()).isEqualTo(real);
        assertThat(use.get(0).path("inEval").asBoolean(true)).isFalse();
        JsonNode evals = api.get("/traces?inEval=true&source=agent-mixed");
        assertThat(evals.size()).isEqualTo(1);
        assertThat(evals.get(0).path("inEval").asBoolean()).isTrue();
    }
}
