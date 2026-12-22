package com.lazydevs.agents.eval.privacy;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.lazydevs.agents.eval.json.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Removes personal data from traces at ingest, before anything is stored. Each kind is replaced with a typed
 * placeholder such as [EMAIL], so scorers still see that a value was present. Card numbers are checked with the
 * Luhn algorithm to avoid masking order numbers. Pattern-based redaction misses some data (names, free-form
 * addresses); treat it as one layer, and use retention limits and access control too.
 */
public final class PiiRedactor {

    public enum Kind { EMAIL, PHONE, CARD, SSN, IBAN, IP }

    private static final Map<Kind, Pattern> PATTERNS = new LinkedHashMap<>();

    static {
        PATTERNS.put(Kind.EMAIL, Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"));
        PATTERNS.put(Kind.IBAN, Pattern.compile("\\b[A-Z]{2}\\d{2}(?: ?[A-Z0-9]{4}){3,7}(?: ?[A-Z0-9]{1,3})?\\b"));
        PATTERNS.put(Kind.CARD, Pattern.compile("\\b(?:\\d[ -]?){12,18}\\d\\b"));
        PATTERNS.put(Kind.SSN, Pattern.compile("\\b\\d{3}-\\d{2}-\\d{4}\\b"));
        PATTERNS.put(Kind.PHONE, Pattern.compile("(?<![\\w#])\\+?\\d{1,3}?[ .-]?\\(?\\d{3}\\)?[ .-]\\d{3}[ .-]\\d{4}\\b"));
        PATTERNS.put(Kind.IP, Pattern.compile("\\b(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\b"));
    }

    private final Set<Kind> kinds;

    public PiiRedactor(Set<Kind> kinds) {
        this.kinds = kinds.isEmpty() ? EnumSet.noneOf(Kind.class) : EnumSet.copyOf(kinds);
    }

    public static PiiRedactor all() {
        return new PiiRedactor(EnumSet.allOf(Kind.class));
    }

    public String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = text;
        for (Map.Entry<Kind, Pattern> e : PATTERNS.entrySet()) {
            if (!kinds.contains(e.getKey())) {
                continue;
            }
            Matcher m = e.getValue().matcher(out);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                boolean replace = e.getKey() != Kind.CARD || luhn(m.group().replaceAll("[ -]", ""));
                m.appendReplacement(sb, Matcher.quoteReplacement(replace ? "[" + e.getKey() + "]" : m.group()));
            }
            m.appendTail(sb);
            out = sb.toString();
        }
        return out;
    }

    public JsonNode redact(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isString()) {
            return Json.text(redact(node.stringValue()));
        }
        if (node.isObject()) {
            ObjectNode o = Json.object();
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                o.set(e.getKey(), redact(e.getValue()));
            }
            return o;
        }
        if (node.isArray()) {
            ArrayNode a = Json.array();
            node.forEach(n -> a.add(redact(n)));
            return a;
        }
        return node;
    }

    static boolean luhn(String digits) {
        if (digits.length() < 13 || digits.length() > 19) {
            return false;
        }
        int sum = 0;
        boolean dbl = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (dbl) {
                d *= 2;
                if (d > 9) d -= 9;
            }
            sum += d;
            dbl = !dbl;
        }
        return sum % 10 == 0;
    }
}
