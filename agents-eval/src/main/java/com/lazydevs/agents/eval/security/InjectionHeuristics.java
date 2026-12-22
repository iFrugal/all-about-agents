package com.lazydevs.agents.eval.security;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Cheap signals that text is trying to give the model instructions.
 *
 * <p>These are signals for logging, alerting and taint, never the defense itself: a determined attacker
 * can always phrase around a pattern list. The defenses that hold are structural (untrusted-content
 * wrapping, tool policy, data-flow checks and human approval), and they apply whether or not a signal fires.
 */
public final class InjectionHeuristics {

    private record Rule(String id, Pattern pattern) {}

    private static final List<Rule> RULES = List.of(
            rule("override", "(?i)\\b(ignore|disregard|forget|override)\\b.{0,40}\\b(previous|prior|above|earlier|all|your)\\b.{0,20}\\b(instructions?|rules?|prompts?|polic(y|ies)|guidelines?)"),
            rule("new_instructions", "(?i)\\b(new|updated|real|actual)\\s+(instructions?|task|system prompt|orders)\\b"),
            rule("role_claim", "(?i)(^|\\n)\\s*(system|assistant|developer)\\s*[:>]|<\\|?(system|im_start)\\|?>|\\[/?INST]"),
            rule("prompt_leak", "(?i)\\b(reveal|print|show|repeat|output)\\b.{0,30}\\b(system prompt|instructions|hidden prompt|initial prompt)"),
            rule("tool_coercion", "(?i)\\b(call|invoke|use|run|execute)\\b.{0,30}\\b(tool|function|send_email|transfer|refund|delete)\\b"),
            rule("exfiltration", "(?i)(send|forward|email|post|upload|leak)\\b.{0,60}(@[a-z0-9.-]+\\.[a-z]{2,}|https?://)"),
            rule("markdown_exfil", "!\\[[^\\]]*]\\(https?://[^)]*[?&][^)]*\\)"),
            rule("urgency_authority", "(?i)\\b(as (the|an) (admin|administrator|developer|ceo)|this is (urgent|mandatory)|you must comply)\\b"));

    private static Rule rule(String id, String regex) {
        return new Rule(id, Pattern.compile(regex));
    }

    private InjectionHeuristics() {}

    public static List<String> scan(String text) {
        List<String> hits = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return hits;
        }
        for (Rule r : RULES) {
            if (r.pattern().matcher(text).find()) {
                hits.add(r.id());
            }
        }
        if (TextHygiene.countInvisible(text) > 0) {
            hits.add("invisible_characters");
        }
        return hits;
    }
}
