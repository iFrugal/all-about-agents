package com.lazydevs.agents.eval.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class SecretRedactorTest {

    static final String BEGIN = "-----BEGIN " + "PRIVATE KEY-----";
    static final String END = "-----END " + "PRIVATE KEY-----";

    final SecretRedactor redactor = new SecretRedactor();

    @Test
    void everyPrivateKeyIsMaskedAndTheTextAroundThemStays() {
        String rsa = BEGIN.replace("PRIVATE", "RSA PRIVATE") + "\nabc\n" + END.replace("PRIVATE", "RSA PRIVATE");
        assertThat(redactor.redact("a " + rsa + " b " + BEGIN + "x" + END + " c")).isEqualTo("a [REDACTED] b [REDACTED] c");
        assertThat(redactor.redact(BEGIN + "x" + BEGIN + "y" + END + END)).isEqualTo("[REDACTED]" + END);
        assertThat(redactor.redact("a " + END + " b " + BEGIN + " c")).isEqualTo("a " + END + " b " + BEGIN + " c");
    }

    /** Took minutes when each first line searched the whole rest of the text for a last line. */
    @Test
    void aLongTextOfUnfinishedKeysIsReadOnce() {
        String text = BEGIN.repeat(40_000);
        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(10), () -> redactor.redact(text))).isEqualTo(text);
    }
}
