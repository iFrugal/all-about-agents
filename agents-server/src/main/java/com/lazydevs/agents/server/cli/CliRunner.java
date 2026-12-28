package com.lazydevs.agents.server.cli;

import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.context.ApplicationContext;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.security.SecretRedactor;
import picocli.CommandLine;

/** Runs the picocli command tree inside the Spring context, so commands get services injected. */
@Component
public class CliRunner implements CommandLineRunner, ExitCodeGenerator {

    private final ApplicationContext ctx;
    private int exitCode;

    public CliRunner(ApplicationContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public void run(String... args) {
        if (args.length > 0 && args[0].equals("serve")) {
            return;
        }
        CommandLine.IFactory factory = new CommandLine.IFactory() {
            @Override
            public <K> K create(Class<K> cls) throws Exception {
                try {
                    return ctx.getBean(cls);
                } catch (NoSuchBeanDefinitionException e) {
                    // Not one of ours, for example picocli's own help. A command that is ours but cannot be built fails below.
                    return CommandLine.defaultFactory().create(cls);
                }
            }
        };
        CommandLine cmd = new CommandLine(RootCommand.class, factory);
        cmd.setExecutionExceptionHandler((ex, line, parse) -> {
            printError(line, ex);
            return 2;
        });
        try {
            // Builds the command, which execute would report with a stack trace and the exit code of a blocked gate.
            cmd.parseArgs(args);
        } catch (CommandLine.ParameterException e) {
            // Reported by execute, with the usage.
        } catch (CommandLine.InitializationException e) {
            // Its services did not start, for example because the database could not be migrated.
            printError(cmd, NestedExceptionUtils.getMostSpecificCause(e));
            exitCode = 2;
            return;
        }
        exitCode = cmd.execute(args);
    }

    private static void printError(CommandLine line, Throwable e) {
        line.getErr().println("error: " + SecretRedactor.global().redact(String.valueOf(e.getMessage())));
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }
}
