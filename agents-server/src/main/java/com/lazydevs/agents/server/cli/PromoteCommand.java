package com.lazydevs.agents.server.cli;

import java.util.List;
import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.service.Promoter;
import com.lazydevs.agents.server.store.ResultStore;
import com.lazydevs.agents.server.store.TraceStore;
import com.lazydevs.agents.eval.json.Json;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "promote", description = "Turn a stored trace into a dataset case (a production failure becomes a regression test).")
public class PromoteCommand implements Callable<Integer> {
    @Parameters(index = "0", arity = "0..1", description = "Trace id (omit with --list)") String traceId;
    @Option(names = "--to", description = "Dataset JSONL file in the workspace to append to") String dataset;
    @Option(names = "--id", description = "Case id (default prod-<trace id>)") String caseId;
    @Option(names = "--expect", split = ",", defaultValue = "end_state,tool_calls",
            description = "Draft expectations from the trace: end_state, tool_calls, output") List<String> expect;
    @Option(names = "--list", description = "List recent stored traces") boolean list;
    @Option(names = "--source", description = "With --list: only this source") String source;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final Promoter promoter;
    private final TraceStore traces;

    public PromoteCommand(Promoter promoter, TraceStore traces) {
        this.promoter = promoter;
        this.traces = traces;
    }

    @Override
    public Integer call() throws Exception {
        if (list || traceId == null) {
            traces.list(tenant, source, 50).forEach(r -> System.out.printf("%-24s %-10s %-26s %s%n", r.id(), r.source(), r.caseId(), r.receivedAt()));
            return 0;
        }
        if (dataset == null) {
            throw new IllegalArgumentException("--to <dataset.jsonl> is required");
        }
        var c = promoter.promote(tenant, ReviewCommand.actor(), traceId, dataset, caseId, expect);
        System.out.println("added case " + c.path("id").asString() + " to " + dataset + " (tagged needs-review; check its expectations)");
        System.out.println(Json.write(c));
        return 0;
    }
}
