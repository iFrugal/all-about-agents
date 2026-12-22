package com.lazydevs.agents.server.cli;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.dataset.DatasetLoader;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.EvalCase;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "dataset-diff", description = "Compare two dataset versions: added, removed and changed cases.")
public class DatasetDiffCommand implements Callable<Integer> {
    @Parameters(index = "0") Path older;
    @Parameters(index = "1") Path newer;

    @Override
    public Integer call() throws Exception {
        var a = new DatasetLoader().load(older);
        var b = new DatasetLoader().load(newer);
        Map<String, EvalCase> ma = a.cases().stream().collect(Collectors.toMap(EvalCase::id, Function.identity()));
        Map<String, EvalCase> mb = b.cases().stream().collect(Collectors.toMap(EvalCase::id, Function.identity()));
        System.out.printf("%s (%s, %d cases) -> %s (%s, %d cases)%n", older, a.hash(), a.cases().size(), newer, b.hash(), b.cases().size());
        int added = 0, removed = 0, changed = 0;
        for (String id : mb.keySet()) {
            if (!ma.containsKey(id)) {
                System.out.println("  + " + id);
                added++;
            } else if (!Json.canonical(ma.get(id)).equals(Json.canonical(mb.get(id)))) {
                System.out.println("  ~ " + id);
                changed++;
            }
        }
        for (String id : ma.keySet()) {
            if (!mb.containsKey(id)) {
                System.out.println("  - " + id);
                removed++;
            }
        }
        System.out.printf("%d added, %d removed, %d changed%n", added, removed, changed);
        return 0;
    }
}
