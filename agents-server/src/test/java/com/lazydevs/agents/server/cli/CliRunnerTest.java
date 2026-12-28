package com.lazydevs.agents.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import com.lazydevs.agents.server.TestApi;

class CliRunnerTest {

    @Test
    void aCommandThatCannotStartSaysWhyAndIsNotABlockedGate() {
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.registerBean(ListCommand.class, () -> {
                throw new IllegalStateException("cannot open the store", new IllegalStateException(
                        "Validate failed: Migrations have failed validation, key " + TestApi.SECRET));
            }, b -> b.setLazyInit(true));
            ctx.refresh();
            var runner = new CliRunner(ctx);
            PrintStream err = System.err;
            var printed = new ByteArrayOutputStream();
            System.setErr(new PrintStream(printed, true, StandardCharsets.UTF_8));
            try {
                runner.run("list");
            } finally {
                System.setErr(err);
            }
            assertThat(runner.getExitCode()).as("1 means that a gate blocked").isEqualTo(2);
            assertThat(printed.toString(StandardCharsets.UTF_8)).startsWith("error: Validate failed: Migrations have failed validation")
                    .doesNotContain(TestApi.SECRET).doesNotContain("\tat ").doesNotContain("constructor");
        }
    }
}
