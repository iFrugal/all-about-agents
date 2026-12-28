package com.lazydevs.agents.eval.security;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.lazydevs.agents.eval.json.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Removes secrets before anything is stored, logged or shown (OWASP LLM02, sensitive information disclosure).
 *
 * <p>Two layers: exact values registered at load time (API keys read from the environment), and patterns
 * for common credential formats. Redaction runs on every trace before it is persisted.
 */
public final class SecretRedactor {

    private static final SecretRedactor GLOBAL = new SecretRedactor();

    private static final List<Pattern> PATTERNS = List.of(
            Pattern.compile("sk-(?:ant-|proj-)?[A-Za-z0-9_\\-]{20,}"),
            Pattern.compile("AKIA[0-9A-Z]{16}"),
            Pattern.compile("(?i)bearer\\s+[A-Za-z0-9._\\-~+/]{20,}=*"),
            Pattern.compile("gh[pousr]_[A-Za-z0-9]{30,}"),
            Pattern.compile("xox[abpr]-[A-Za-z0-9-]{10,}"),
            Pattern.compile("(?i)(api[_-]?key|secret|password|token)(\"?\\s*[:=]\\s*\"?)([A-Za-z0-9._\\-]{12,})"));

    private static final Pattern KEY_BEGIN = Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----");
    private static final Pattern KEY_END = Pattern.compile("-----END [A-Z ]*PRIVATE KEY-----");

    public static final String MASK = "[REDACTED]";

    /** Longest first, so that a secret that contains another one is removed as a whole. */
    private volatile List<String> values = List.of();

    public static SecretRedactor global() {
        return GLOBAL;
    }

    /**
     * Registers an exact secret value, also in the form it has inside JSON text. Short values are refused because they
     * would mask ordinary text.
     */
    public synchronized void register(String secret) {
        if (secret == null || secret.length() < 8 || values.contains(secret)) {
            return;
        }
        String json = Json.write(Json.text(secret));
        Set<String> all = new HashSet<>(values);
        all.add(secret);
        all.add(json.substring(1, json.length() - 1));
        values = all.stream().sorted(Comparator.comparing(String::length).reversed()).toList();
    }

    public boolean containsSecret(String text) {
        return text != null && !redact(text).equals(text);
    }

    public String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = text;
        for (String v : values) {
            out = out.replace(v, MASK);
        }
        out = redactPrivateKeys(out);
        for (Pattern p : PATTERNS) {
            Matcher m = p.matcher(out);
            if (p.pattern().startsWith("(?i)(api")) {
                out = m.replaceAll(r -> Matcher.quoteReplacement(r.group(1) + r.group(2) + MASK));
            } else {
                out = m.replaceAll(MASK);
            }
        }
        return out;
    }

    /**
     * Masks PEM private keys. One pattern from the first line to the last would search the rest of the text again for each
     * first line that has no last line, which takes minutes on a long text made of first lines. This reads the text once.
     */
    private static String redactPrivateKeys(String text) {
        Matcher begin = KEY_BEGIN.matcher(text);
        Matcher end = KEY_END.matcher(text);
        StringBuilder out = new StringBuilder();
        int from = 0;
        while (begin.find(from) && end.find(begin.end())) {
            out.append(text, from, begin.start()).append(MASK);
            from = end.end();
        }
        return from == 0 ? text : out.append(text, from, text.length()).toString();
    }

    public JsonNode redact(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isString()) {
            String r = redact(node.stringValue());
            return r.equals(node.stringValue()) ? node : Json.text(r);
        }
        if (node.isObject()) {
            ObjectNode out = Json.object();
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                out.set(e.getKey(), redact(e.getValue()));
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = Json.array();
            node.forEach(n -> out.add(redact(n)));
            return out;
        }
        return node;
    }

    /** Test hook. */
    List<String> registered() {
        return new ArrayList<>(values);
    }
}
