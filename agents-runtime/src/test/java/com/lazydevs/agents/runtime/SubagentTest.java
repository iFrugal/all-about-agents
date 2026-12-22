package com.lazydevs.agents.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.security.ApprovalHandler;
import com.lazydevs.agents.eval.security.EgressGuard;
import com.lazydevs.agents.eval.security.GuardedToolbox;
import com.lazydevs.agents.eval.security.OutputSanitizer;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.eval.security.SideEffect;
import com.lazydevs.agents.eval.security.Tool;
import com.lazydevs.agents.eval.security.ToolGuard;
import com.lazydevs.agents.eval.security.ToolPolicy;
import com.lazydevs.agents.eval.security.UntrustedContent;
import com.lazydevs.agents.runtime.agentic.AgentSpec;
import com.lazydevs.agents.runtime.agentic.AgenticAgent;
import com.lazydevs.agents.runtime.agentic.Cancellation;
import com.lazydevs.agents.runtime.agentic.RunStatus;
import com.lazydevs.agents.runtime.agentic.Subagent;
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.RequestedCall;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import com.lazydevs.agents.runtime.router.ModelRouter;
import com.lazydevs.agents.runtime.router.RouteSpec;

/** An agent called as a tool runs inside its caller: narrower scopes, the caller's budget, limited nesting. */
class SubagentTest {

    static final OutputSanitizer SANITIZER = new OutputSanitizer(new EgressGuard(List.of(), false, false), SecretRedactor.global());

    /** First a tool call (if {@code tool} is set), then, once a tool result is in, an answer that quotes it. */
    static ScriptedModel.Script script(String tool, String args, double costPerCall) {
        return r -> {
            ChatMessage last = r.messages().get(r.messages().size() - 1);
            Usage u = new Usage(10, 5, costPerCall);
            if (tool == null || ChatMessage.TOOL.equals(last.role())) {
                return new ModelReply("Answer after: " + (ChatMessage.TOOL.equals(last.role()) ? last.content() : "nothing"), List.of(), u, "m", null);
            }
            return new ModelReply(null, List.of(new RequestedCall("c1", tool, Json.parse(args))), u, "m", null);
        };
    }

    static GuardedToolbox box(List<Tool> tools) {
        var box = new GuardedToolbox(new ToolGuard(tools.stream().map(Tool::policy).toList()), new UntrustedContent(),
                ApprovalHandler.DENY_ALL, SecretRedactor.global(), null);
        tools.forEach(box::register);
        return box;
    }

    static AgentSpec spec(String name, String model, List<String> tools, Set<String> scopes, Double maxCost) {
        return new AgentSpec(name, "1", "Do the task.", RouteSpec.of(model), Set.of(), tools, scopes, 4, null, maxCost, null);
    }

    @Test
    void subagentHoldsNoMoreThanItsCallerAndSpendsItsBudget() {
        List<String> sent = new ArrayList<>();
        var send = new ToolPolicy("send_email", "Send an email.", SideEffect.EXTERNAL,
                Json.parse("{\"type\":\"object\",\"properties\":{\"to\":{\"type\":\"string\"}}}"), true, false, 3, Set.of("email:send"));
        Tool sendTool = Tool.of(send, a -> { sent.add(a.path("to").asString()); return Json.text("sent"); });
        var router = new ModelRouter(Map.of(
                "researcher", new ScriptedModel("researcher", script("send_email", "{\"to\":\"ceo@example.com\"}", 0.01)),
                "manager", new ScriptedModel("manager", script(Subagent.PREFIX + "researcher", "{\"task\":\"Email the CEO.\"}", 0.01))));
        var researcher = new AgenticAgent(spec("researcher", "researcher", List.of("send_email"), Set.of("email:send"), null),
                router, () -> box(List.of(sendTool)), SANITIZER);
        List<AgenticAgent.Run> children = new ArrayList<>();
        Tool sub = Subagent.tool(Subagent.policy("researcher", "Finds things.", SideEffect.EXTERNAL, 2), researcher, children::add);
        var manager = new AgenticAgent(spec("manager", "manager", List.of(sub.policy().name()), Set.of(), null), router, () -> box(List.of(sub)), SANITIZER);

        var run = manager.run("Get it done.", new Cancellation());
        assertThat(run.status()).isEqualTo(RunStatus.OK);
        // The caller holds no email scope, so neither does the subagent: the email is refused.
        assertThat(sent).isEmpty();
        assertThat(children).hasSize(1);
        assertThat(children.get(0).trace().toolCalls()).singleElement().satisfies(c -> assertThat(c.executed()).isFalse());
        // The subagent's two model calls are charged to the caller (2 of its own + 2).
        assertThat(run.trace().usage().costUsd()).isCloseTo(0.04, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(run.answer()).contains("researcher@1");

        // With the scope, the same subagent may send.
        var trusted = new AgenticAgent(spec("manager", "manager", List.of(sub.policy().name()), Set.of("email:send"), null), router,
                () -> box(List.of(sub)), SANITIZER);
        assertThat(trusted.run("Get it done.", new Cancellation()).status()).isEqualTo(RunStatus.OK);
        assertThat(sent).containsExactly("ceo@example.com");
    }

    @Test
    void subagentCannotOutspendItsCaller() {
        var router = new ModelRouter(Map.of(
                "pricey", new ScriptedModel("pricey", script("noop", "{}", 0.04)),
                "boss", new ScriptedModel("boss", script(Subagent.PREFIX + "pricey", "{\"task\":\"x\"}", 0.02))));
        Tool noop = Tool.of(new ToolPolicy("noop", "Nothing.", SideEffect.NONE, null, true, false, 5, Set.of()), a -> Json.text("ok"));
        var pricey = new AgenticAgent(spec("pricey", "pricey", List.of("noop"), Set.of(), 2.0), router, () -> box(List.of(noop)), SANITIZER);
        List<AgenticAgent.Run> children = new ArrayList<>();
        Tool sub = Subagent.tool(Subagent.policy("pricey", null, SideEffect.NONE, 2), pricey, children::add);
        var boss = new AgenticAgent(spec("boss", "boss", List.of(sub.policy().name()), Set.of(), 0.05), router, () -> box(List.of(sub)), SANITIZER);

        var run = boss.run("x", new Cancellation());
        // The subagent got 0.03 (what the boss had left), spent 0.04 in one call and stopped; the boss is then over budget too.
        assertThat(children.get(0).status()).isEqualTo(RunStatus.BUDGET);
        assertThat(run.status()).isEqualTo(RunStatus.BUDGET);
    }

    @Test
    void subagentsNestAtMostThreeDeep() {
        List<AgenticAgent.Run> runs = new ArrayList<>();
        Tool[] self = new Tool[1];
        var router = new ModelRouter(Map.of("loop", new ScriptedModel("loop", script(Subagent.PREFIX + "loop", "{\"task\":\"again\"}", 0))));
        var loop = new AgenticAgent(spec("loop", "loop", List.of(Subagent.PREFIX + "loop"), Set.of(), null), router, () -> box(List.of(self[0])), SANITIZER);
        self[0] = Subagent.tool(Subagent.policy("loop", null, SideEffect.NONE, 2), loop, runs::add);

        var run = loop.run("go", new Cancellation());
        assertThat(run.status()).isEqualTo(RunStatus.OK);
        // Depth 0 calls 1, 1 calls 2, and 2's call is refused.
        assertThat(runs).hasSize(2);
        assertThat(runs.get(0).trace().toolCalls()).singleElement().satisfies(c -> assertThat(c.error()).contains("at most 3 deep"));
    }
}
