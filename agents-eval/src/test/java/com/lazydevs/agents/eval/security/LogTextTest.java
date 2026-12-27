package com.lazydevs.agents.eval.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LogTextTest {

    @Test
    void textFromOutsideStaysOnOneLogLine() {
        assertThat(LogText.line("bot\r\n2026-01-01 INFO forged\nx y\u0085z")).isEqualTo("bot 2026-01-01 INFO forged x y z");
        assertThat(LogText.line("a\u001b[31m\tb")).isEqualTo("a [31m b");
        assertThat(LogText.line("claims-intake")).isEqualTo("claims-intake");
        assertThat(LogText.line(null)).isEqualTo("null");
    }

    @Test
    void secretsAreMasked() {
        assertThat(LogText.line("refused: bearer abcdefghijklmnopqrstuvwxyz")).isEqualTo("refused: " + SecretRedactor.MASK);
    }
}
