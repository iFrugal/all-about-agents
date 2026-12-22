package com.lazydevs.agents.server.cli;

import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.store.ResultStore;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "baseline", description = "Pin an experiment as the named baseline (for canaries and the CI gate).")
public class BaselineCommand implements Callable<Integer> {
    @Parameters(index = "0", description = "Baseline name") String name;
    @Parameters(index = "1", arity = "0..1", description = "Experiment id to pin; omit to show the current baseline") String id;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final ResultStore store;

    public BaselineCommand(ResultStore store) {
        this.store = store;
    }

    @Override
    public Integer call() {
        if (id == null) {
            System.out.println(store.baseline(tenant, name).orElse("(no baseline named " + name + ")"));
            return 0;
        }
        store.setBaseline(tenant, name, id);
        System.out.println("baseline " + name + " -> " + id);
        return 0;
    }
}
