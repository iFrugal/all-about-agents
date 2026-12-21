package dev.agentrel.app.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;

import dev.agentrel.app.review.ReviewService;
import dev.agentrel.app.store.JdbcJudgeCache;
import dev.agentrel.app.store.ResultStore;
import dev.agentrel.app.store.TraceStore;
import dev.agentrel.core.config.ConfigLoader;
import dev.agentrel.core.config.ScorerSpec;
import dev.agentrel.core.dataset.Dataset;
import dev.agentrel.core.dataset.DatasetLoader;
import dev.agentrel.core.judge.CachingJudgeGateway;
import dev.agentrel.core.judge.JudgeGateway;
import dev.agentrel.core.model.ExperimentResult;
import dev.agentrel.core.run.Runner;
import dev.agentrel.core.scoring.ScorerContext;
import dev.agentrel.core.scoring.ScorerRegistry;
import dev.agentrel.core.security.SecretRedactor;
import dev.agentrel.core.target.TargetRegistry;
import dev.agentrel.core.target.Target;
import dev.agentrel.core.config.TargetSpec;
import dev.agentrel.core.config.JudgeSpec;
import dev.agentrel.core.conversation.ConversationTarget;
import dev.agentrel.core.conversation.ConversationalAgent;
import dev.agentrel.core.conversation.LlmUser;
import dev.agentrel.core.conversation.ScriptedUser;
import dev.agentrel.core.conversation.UserSimulator;
import dev.agentrel.core.json.Json;
import dev.agentrel.core.model.EvalCase;
import dev.agentrel.demo.RetailTarget;

/** Loads a config, runs it, stores the result. Shared by the CLI, the API and the scheduler. */
@Service
public class EvalService {

    private final ResultStore store;
    private final JudgeGateway judge;
    private final JdbcJudgeCache cache;
    private final ScorerRegistry scorers = ScorerRegistry.withBuiltins();
    private final TraceStore traces;
    private final ReviewService reviews;

    private final dev.agentrel.app.platform.Metering metering;
    private final dev.agentrel.app.harness.AgentService agents;

    public EvalService(ResultStore store, JudgeGateway judge, JdbcJudgeCache cache, TraceStore traces, ReviewService reviews,
                       dev.agentrel.app.platform.Metering metering, dev.agentrel.app.harness.AgentService agents) {
        this.agents = agents;
        this.metering = metering;
        this.store = store;
        this.judge = judge;
        this.cache = cache;
        this.traces = traces;
        this.reviews = reviews;
    }

    public record Prepared(ConfigLoader.Loaded loaded, Dataset dataset) {}

    public Prepared prepare(Path configFile) throws IOException {
        ConfigLoader.Loaded loaded = new ConfigLoader().load(configFile);
        Dataset ds = new DatasetLoader().load(loaded.resolve(loaded.config().dataset()));
        return new Prepared(loaded, ds);
    }

    public ExperimentResult run(String tenant, Prepared p, Runner.Listener listener) {
        var cfg = p.loaded().config();
        metering.check(tenant, p.dataset().cases().size() * cfg.trialsOrDefault());
        var gateway = new CachingJudgeGateway(judge, cache);
        var runner = new Runner(scorers, new ScorerContext(gateway, cfg.judgeOrDefault()), SecretRedactor.global());
        ExperimentResult r = runner.run(cfg, p.loaded().configHash(), p.dataset(), targets(tenant).create(cfg.target()), listener,
                advisoryJudges(tenant, p));
        store.save(tenant, r);
        metering.record(tenant, r);
        return r;
    }

    /** LLM judges in this config that have not passed calibration; they report but do not gate. */
    public Set<String> advisoryJudges(String tenant, Prepared p) {
        var cfg = p.loaded().config();
        return reviews.advisoryJudges(tenant, cfg.scorers(), cfg.judgeOrDefault());
    }

    /** The judge with no cache in front of it, for rechecks that must see what the model answers today. */
    public JudgeGateway uncachedJudge() {
        return judge;
    }

    public List<String> injectionScorers(Prepared p) {
        return p.loaded().config().scorers().stream().filter(s -> "injection".equals(s.type()))
                .map(ScorerSpec::effectiveName).toList();
    }

    public ScorerRegistry scorers() {
        return scorers;
    }

    /** Targets are built per tenant, so an imported-trace target only ever sees its own tenant's traces. */
    public TargetRegistry targets(String tenant) {
        TargetRegistry reg = new TargetRegistry()
                .register("retail-sim", RetailTarget::new)
                .register("traces", spec -> new ImportedTraceTarget(spec, traces, tenant))
                .register("agent", spec -> new dev.agentrel.app.harness.AgentTarget(spec, agents, tenant));
        reg.register("conversation", spec -> conversation(spec, reg));
        return reg;
    }

    /**
     * Multi-turn target. options.agent is the agent's own target spec (any type); each turn it receives the case
     * input with "messages" set to the conversation so far. options.user is "scripted" (default, from the case's
     * scenario.turns) or "llm" (options.userModel plays the persona in scenario.persona and scenario.goal).
     */
    private Target conversation(TargetSpec spec, TargetRegistry reg) {
        var opts = spec.options() == null ? Json.object() : spec.options();
        if (!opts.has("agent")) {
            throw new IllegalArgumentException("conversation target needs options.agent");
        }
        TargetSpec agentSpec = Json.MAPPER.treeToValue(opts.get("agent"), TargetSpec.class);
        if ("conversation".equals(agentSpec.type())) {
            throw new IllegalArgumentException("a conversation agent cannot itself be a conversation");
        }
        Target inner = reg.create(agentSpec);
        UserSimulator user = "llm".equals(opts.path("user").asString("scripted"))
                ? new LlmUser(new CachingJudgeGateway(judge, cache), Json.MAPPER.treeToValue(opts.path("userModel"), JudgeSpec.class))
                : new ScriptedUser();
        ConversationalAgent agent = history -> {
            var msgs = Json.array();
            history.forEach(m -> msgs.addObject().put("role", m.role()).put("content", m.text()));
            var in = Json.object();
            in.set("messages", msgs);
            return inner.invoke(new EvalCase("turn", in, java.util.Map.of(), List.of()), 1);
        };
        return new ConversationTarget(spec.version() != null ? spec.version() : inner.version(), agent, user);
    }
}
