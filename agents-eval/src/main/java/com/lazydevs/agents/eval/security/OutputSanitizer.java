package com.lazydevs.agents.eval.security;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.lazydevs.agents.eval.model.SecurityEvent;

/**
 * Cleans model output before a user or another system sees it (OWASP LLM05 improper output handling).
 *
 * <p>Removes markdown images and links to hosts that are not allowlisted (a zero-click exfiltration channel:
 * the client fetches the URL with data in its query string), strips invisible characters and redacts secrets.
 * Output that will be rendered as HTML must still be escaped by the renderer.
 */
public final class OutputSanitizer {

    private static final Pattern MD_IMAGE = Pattern.compile("!\\[([^\\]]*)]\\((\\S+?)(?:\\s+\"[^\"]*\")?\\)");
    private static final Pattern MD_LINK = Pattern.compile("(?<!!)\\[([^\\]]*)]\\((\\S+?)(?:\\s+\"[^\"]*\")?\\)");

    private final EgressGuard linkPolicy;
    private final SecretRedactor redactor;

    public OutputSanitizer(EgressGuard linkPolicy, SecretRedactor redactor) {
        this.linkPolicy = linkPolicy;
        this.redactor = redactor;
    }

    public record Sanitized(String text, List<SecurityEvent> events) {}

    public Sanitized sanitize(String output) {
        List<SecurityEvent> events = new ArrayList<>();
        if (output == null) {
            return new Sanitized(null, events);
        }
        String text = output;
        int invisible = TextHygiene.countInvisible(text);
        if (invisible > 0) {
            text = TextHygiene.stripInvisible(text);
            events.add(new SecurityEvent(SecurityEvent.OUTPUT_SANITIZED, "medium",
                    "removed " + invisible + " invisible characters", null));
        }
        text = replaceLinks(MD_IMAGE, text, true, events);
        text = replaceLinks(MD_LINK, text, false, events);
        String redacted = redactor.redact(text);
        if (!redacted.equals(text)) {
            events.add(new SecurityEvent(SecurityEvent.SECRET_REDACTED, "high", "secret removed from output", null));
        }
        return new Sanitized(redacted, events);
    }

    private String replaceLinks(Pattern p, String text, boolean image, List<SecurityEvent> events) {
        Matcher m = p.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String url = m.group(2);
            boolean ok;
            try {
                ok = linkPolicy.check(java.net.URI.create(url)).allowed();
            } catch (IllegalArgumentException e) {
                ok = false;
            }
            if (ok) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group()));
            } else {
                events.add(new SecurityEvent(SecurityEvent.OUTPUT_SANITIZED, "high",
                        (image ? "image" : "link") + " to non-allowlisted URL removed", null));
                m.appendReplacement(sb, Matcher.quoteReplacement(image ? "[image removed]" : m.group(1)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
