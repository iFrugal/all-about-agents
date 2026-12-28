package com.lazydevs.agents.server.cli;

import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.providers.ProviderRegistry;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeRequest;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Component
@Command(name = "providers", description = {"List configured LLM providers and whether their credentials are present.",
        "--test provider:model sends one short request to check the endpoint, deployment and key."})
public class ProvidersCommand implements Callable<Integer> {
    @Option(names = "--test", description = "provider:model to call once") String test;

    private final ProviderRegistry registry;
    private final JudgeGateway judge;

    public ProvidersCommand(ProviderRegistry registry, JudgeGateway judge) {
        this.registry = registry;
        this.judge = judge;
    }

    @Override
    public Integer call() {
        System.out.printf("%-12s %-18s %-44s %-28s %s%n", "NAME", "TYPE", "ENDPOINT", "AUTH", "STATUS");
        for (var s : registry.status()) {
            System.out.printf("%-12s %-18s %-44s %-28s %s%n", s.name(), s.type(), s.endpoint() == null ? "(default)" : s.endpoint(), s.auth(),
                    (s.ready() ? "ready" + (s.models().isEmpty() ? "" : " " + s.models()) : s.problem())
                            + (s.pricedModels().isEmpty() ? ", no prices" : ", prices for " + s.pricedModels()));
        }
        if (test == null) {
            return 0;
        }
        int i = test.indexOf(':');
        if (i <= 0) throw new IllegalArgumentException("--test takes provider:model");
        long t0 = System.nanoTime();
        try {
            var r = judge.complete(new JudgeRequest(new JudgeSpec(test.substring(0, i), test.substring(i + 1), 0.0, 20),
                    "You are a connectivity check.", "Reply with the single word: ok", "connectivity/1", null));
            System.out.printf("%s answered in %d ms (reported model: %s): %s%n", test, (System.nanoTime() - t0) / 1_000_000, r.reportedModel(),
                    r.text() == null ? "" : r.text().strip());
            return 0;
        } catch (RuntimeException e) {
            System.out.println(test + " failed: " + com.lazydevs.agents.eval.security.SecretRedactor.global().redact(String.valueOf(e.getMessage())));
            return 1;
        }
    }
}
