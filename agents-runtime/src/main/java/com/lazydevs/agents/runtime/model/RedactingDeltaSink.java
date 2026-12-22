package com.lazydevs.agents.runtime.model;

import com.lazydevs.agents.eval.security.SecretRedactor;

/**
 * Removes secrets from streamed text before it leaves the platform. A secret can be split across chunks, and some
 * patterns span words ("Bearer x", "api_key = x"), so the last few words are held back and text is redacted only
 * once it is followed by {@value #HOLD_WORDS} more word boundaries; {@link #flush()} sends the rest. A multi-line
 * private key block can still slip through a stream split by line; the final reply is always fully redacted.
 */
public final class RedactingDeltaSink implements DeltaSink {

    private static final int MAX_HELD = 4096;
    static final int HOLD_WORDS = 3;

    private final DeltaSink out;
    private final SecretRedactor redactor;
    private final StringBuilder held = new StringBuilder();

    public RedactingDeltaSink(DeltaSink out, SecretRedactor redactor) {
        this.out = out;
        this.redactor = redactor;
    }

    @Override
    public synchronized void delta(String text) {
        if (text == null || text.isEmpty()) return;
        held.append(text);
        int cut = boundary(held);
        if (cut < 0) {
            if (held.length() >= MAX_HELD) flush();
            return;
        }
        String ready = redactor.redact(held.substring(0, cut + 1));
        // Send only when no secret pattern runs across the cut; otherwise wait for more text.
        if (!redactor.redact(held.toString()).startsWith(ready)) {
            if (held.length() >= MAX_HELD) flush();
            return;
        }
        held.delete(0, cut + 1);
        out.delta(ready);
    }

    @Override
    public synchronized void restart(String failedModel, String reason) {
        held.setLength(0);
        out.restart(failedModel, reason);
    }

    public synchronized void flush() {
        if (!held.isEmpty()) {
            out.delta(redactor.redact(held.toString()));
            held.setLength(0);
        }
    }

    /** The whitespace before the last {@value #HOLD_WORDS} words, or -1. */
    private static int boundary(CharSequence s) {
        int seen = 0;
        for (int i = s.length() - 1; i >= 0; i--) {
            if (Character.isWhitespace(s.charAt(i)) && (i == 0 || !Character.isWhitespace(s.charAt(i - 1))) && ++seen == HOLD_WORDS) return i;
        }
        return -1;
    }
}
