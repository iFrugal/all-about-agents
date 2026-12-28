package com.lazydevs.agents.server.service.targets;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.config.TargetSpec;
import com.lazydevs.agents.eval.conversation.ConversationTarget;
import com.lazydevs.agents.eval.conversation.ConversationalAgent;
import com.lazydevs.agents.eval.conversation.UserSimulatorFactory;
import com.lazydevs.agents.eval.judge.CachingJudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeCache;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.target.Target;
import com.lazydevs.agents.eval.target.TargetContext;
import com.lazydevs.agents.eval.target.TargetFactory;

/**
 * Multi-turn target "conversation". options.agent is the agent's own target spec (any type); each turn it receives the
 * case input with "messages" set to the conversation so far. options.user names a {@link UserSimulatorFactory}:
 * "scripted" (default, from the case's scenario.turns), "llm" (options.userModel plays scenario.persona and
 * scenario.goal), or any registered plugin.
 */
@Component
public class ConversationTargetFactory implements TargetFactory {

    private final Map<String, UserSimulatorFactory> users = new LinkedHashMap<>();
    private final JudgeGateway judge;
    private final JudgeCache cache;

    public ConversationTargetFactory(List<UserSimulatorFactory> users, JudgeGateway judge, JudgeCache cache) {
        this.users.put(UserSimulatorFactory.SCRIPTED.name(), UserSimulatorFactory.SCRIPTED);
        this.users.put(UserSimulatorFactory.LLM.name(), UserSimulatorFactory.LLM);
        java.util.ServiceLoader.load(UserSimulatorFactory.class).forEach(u -> this.users.put(u.name(), u));
        users.forEach(u -> this.users.put(u.name(), u));
        this.judge = judge;
        this.cache = cache;
    }

    @Override public String type() { return "conversation"; }

    @Override
    public Target create(TargetSpec spec, TargetContext ctx) {
        var opts = spec.options() == null ? Json.object() : spec.options();
        if (!opts.has("agent")) {
            throw new IllegalArgumentException("conversation target needs options.agent");
        }
        TargetSpec agentSpec = Json.MAPPER.treeToValue(opts.get("agent"), TargetSpec.class);
        if (type().equals(agentSpec.type())) {
            throw new IllegalArgumentException("a conversation agent cannot itself be a conversation");
        }
        Target inner = ctx.registry().create(agentSpec);
        String userName = opts.path("user").asString("scripted");
        UserSimulatorFactory user = users.get(userName);
        if (user == null) throw new IllegalArgumentException("unknown user simulator '" + userName + "'. Known: " + users.keySet());
        ConversationalAgent agent = history -> {
            var msgs = Json.array();
            history.forEach(m -> msgs.addObject().put("role", m.role()).put("content", m.text()));
            var in = Json.object();
            in.set("messages", msgs);
            return inner.invoke(new EvalCase("turn", in, java.util.Map.of(), List.of()), 1);
        };
        return new ConversationTarget(spec.version() != null ? spec.version() : inner.version(), inner.usageCounted(), agent,
                user.create(opts, new CachingJudgeGateway(judge, cache)));
    }
}
