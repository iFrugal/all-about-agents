package com.lazydevs.agents.eval.security;

/** Text from outside (names, ids, messages of errors) on its way into the log. */
public final class LogText {

    private LogText() {}

    /** {@code text} on one line and without secrets, so that whoever chose it can neither add a log line nor leak a key. */
    public static String line(String text) {
        if (text == null) return "null";
        return SecretRedactor.global().redact(text).replaceAll("\\R", " ").replaceAll("\\p{Cntrl}", " ");
    }
}
