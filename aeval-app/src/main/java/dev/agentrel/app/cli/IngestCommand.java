package dev.agentrel.app.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import dev.agentrel.app.store.ResultStore;
import dev.agentrel.app.store.TraceStore;
import dev.agentrel.core.json.Json;
import dev.agentrel.core.otel.OtelTraceMapper;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "ingest", description = "Import OpenTelemetry (OTLP JSON) traces so they can be scored with target type 'traces'.")
public class IngestCommand implements Callable<Integer> {
    @Parameters(index = "0", description = "OTLP/HTTP JSON export file") Path file;
    @Option(names = "--source", defaultValue = "otel") String source;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final TraceStore traces;

    public IngestCommand(TraceStore traces) {
        this.traces = traces;
    }

    @Override
    public Integer call() throws Exception {
        var mapped = new OtelTraceMapper().map(Json.parse(Files.readString(file)));
        for (var m : mapped) {
            traces.save(tenant, source, m.traceId(), m.trace(), m.raw());
            System.out.printf("stored trace %s for case %s (%d tool calls)%n", m.traceId(), m.trace().caseId(), m.trace().toolCalls().size());
        }
        return 0;
    }
}
