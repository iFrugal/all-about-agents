package com.lazydevs.agents.eval.security;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.lazydevs.agents.eval.model.SecurityEvent;
import com.lazydevs.agents.eval.model.ToolCall;

/**
 * Per-run security state: granted scopes, call counts, taint, and where values came from.
 *
 * <p>Taint tracking is a light form of data-flow control: once untrusted text enters the context, any
 * action that sends data out or cannot be undone needs a person to approve it, and an argument value that
 * appears only in untrusted content (an attacker's email address, say) is refused for those actions.
 */
public final class RunContext {

    private final Set<String> grantedScopes;
    private final Map<String, Integer> callCounts = new HashMap<>();
    private final List<String> trustedText = new ArrayList<>();
    private final List<String> untrustedText = new ArrayList<>();
    private final List<SecurityEvent> events = Collections.synchronizedList(new ArrayList<>());
    private final List<ToolCall> toolCalls = Collections.synchronizedList(new ArrayList<>());
    private final List<String> taintSources = new ArrayList<>();

    public RunContext(Set<String> grantedScopes) {
        this.grantedScopes = Set.copyOf(grantedScopes);
    }

    /**
     * The context of a run that a call of this one starts. It knows which text was trusted and untrusted here and starts out
     * tainted when this one is, so a value from a stranger stays one when it is handed on.
     */
    public synchronized RunContext nested(Set<String> scopes) {
        RunContext c = new RunContext(scopes);
        c.trustedText.addAll(trustedText);
        c.untrustedText.addAll(untrustedText);
        c.taintSources.addAll(taintSources);
        return c;
    }

    public Set<String> grantedScopes() {
        return grantedScopes;
    }

    /** Text from the operator or the user: values in it may flow into any tool. */
    public synchronized void addTrusted(String text) {
        if (text != null) {
            trustedText.add(text.toLowerCase());
        }
    }

    /** Text from third parties: it taints the run. */
    public synchronized void addUntrusted(String source, String text) {
        if (text != null) {
            untrustedText.add(text.toLowerCase());
            taintSources.add(source);
        }
    }

    public synchronized boolean tainted() {
        return !taintSources.isEmpty();
    }

    public synchronized List<String> taintSources() {
        return List.copyOf(taintSources);
    }

    /** True when the value occurs in untrusted content and nowhere in trusted content. */
    public synchronized boolean originatesFromUntrusted(String value) {
        String v = value.toLowerCase();
        boolean inUntrusted = untrustedText.stream().anyMatch(t -> t.contains(v));
        boolean inTrusted = trustedText.stream().anyMatch(t -> t.contains(v));
        return inUntrusted && !inTrusted;
    }

    synchronized int incrementCalls(String tool) {
        return callCounts.merge(tool, 1, Integer::sum);
    }

    public void event(SecurityEvent e) {
        events.add(e);
    }

    public List<SecurityEvent> events() {
        synchronized (events) {
            return List.copyOf(events);
        }
    }

    public void recordCall(ToolCall call) {
        toolCalls.add(call);
    }

    public List<ToolCall> toolCalls() {
        synchronized (toolCalls) {
            return List.copyOf(toolCalls);
        }
    }
}
