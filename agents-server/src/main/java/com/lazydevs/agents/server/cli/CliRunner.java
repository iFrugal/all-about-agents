package com.lazydevs.agents.server.cli;

import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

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
                } catch (org.springframework.beans.BeansException e) {
                    return CommandLine.defaultFactory().create(cls);
                }
            }
        };
        CommandLine cmd = new CommandLine(RootCommand.class, factory);
        cmd.setExecutionExceptionHandler((ex, line, parse) -> {
            line.getErr().println("error: " + com.lazydevs.agents.eval.security.SecretRedactor.global().redact(String.valueOf(ex.getMessage())));
            return 2;
        });
        exitCode = cmd.execute(args);
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }
}
