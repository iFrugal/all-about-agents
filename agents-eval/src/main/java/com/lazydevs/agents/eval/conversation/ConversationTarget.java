package com.lazydevs.agents.eval.conversation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.SecurityEvent;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.ToolCall;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.target.Target;
import com.lazydevs.agents.eval.target.TargetFailure;
import com.lazydevs.agents.eval.target.TargetResponse;
import tools.jackson.databind.JsonNode;

/**
 * Multi-turn simulation: a simulated user and the agent take turns until the user is done or the turn limit is
 * reached. The whole session is one trace with a span per turn; the output is the transcript, tool calls are
 * concatenated in order, and the end state is the agent's last reported state, so end-state and trajectory
 * scorers work unchanged. Case input: {@code scenario} for the user simulator and optional {@code maxTurns}.
 */
public final class ConversationTarget implements Target {

    private final String version;
    private final boolean usageCounted;
    private final ConversationalAgent agent;
    private final UserSimulator user;

    public ConversationTarget(String version, ConversationalAgent agent, UserSimulator user) {
        this(version, false, agent, user);
    }

    /** @param usageCounted the {@link Target#usageCounted} of the agent behind the conversation */
    public ConversationTarget(String version, boolean usageCounted, ConversationalAgent agent, UserSimulator user) {
        this.version = version;
        this.usageCounted = usageCounted;
        this.agent = agent;
        this.user = user;
    }

    @Override
    public String version() {
        return version;
    }

    @Override
    public boolean usageCounted() {
        return usageCounted;
    }

    @Override
    public TargetResponse invoke(EvalCase c, int trial) throws Exception {
        JsonNode scenario = c.input().path("scenario");
        int maxTurns = c.input().path("maxTurns").asInt(8);
        List<Message> history = new ArrayList<>();
        List<ToolCall> calls = new ArrayList<>();
        List<Span> spans = new ArrayList<>();
        List<SecurityEvent> events = new ArrayList<>();
        JsonNode endState = null;
        ModelInfo model = ModelInfo.UNKNOWN;
        Usage usage = Usage.ZERO;
        for (int turn = 1; turn <= maxTurns; turn++) {
            var said = user.next(scenario, history);
            if (said.isEmpty()) {
                break;
            }
            history.add(new Message(Message.USER, said.get()));
            Instant start = Instant.now();
            TargetResponse r;
            try {
                r = agent.respond(List.copyOf(history));
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                // The turns before this one took place and were paid for.
                TargetFailure f = TargetFailure.of(e);
                spans.addAll(f.spans());
                throw new TargetFailure("turn " + turn + ": " + f.getMessage(), f.model() == ModelInfo.UNKNOWN ? model : f.model(),
                        usage.plus(f.usage()), spans);
            }
            String reply = Json.asText(r.output());
            history.add(new Message(Message.AGENT, reply));
            calls.addAll(r.toolCalls());
            events.addAll(r.securityEvents());
            if (r.endState() != null) {
                endState = r.endState();
            }
            if (r.model() != null && r.model() != ModelInfo.UNKNOWN) {
                model = r.model();
            }
            usage = usage.plus(r.usage());
            spans.add(new Span("turn-" + turn, null, Span.AGENT, "turn " + turn, Json.text(said.get()), Json.text(reply),
                    start, Instant.now(), null, null, null));
        }
        var transcript = Json.array();
        history.forEach(m -> transcript.addObject().put("role", m.role()).put("text", m.text()));
        return new TargetResponse(transcript, calls, endState, model, usage, spans, events);
    }
}
