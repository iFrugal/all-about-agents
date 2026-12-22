package com.lazydevs.agents.server.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.review.ReviewService;
import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.store.ResultStore;
import com.lazydevs.agents.eval.json.Json;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "review", description = "Human review of LLM-judge verdicts: queue, show, label.",
        subcommands = {ReviewCommand.Enqueue.class, ReviewCommand.ListItems.class, ReviewCommand.Show.class, ReviewCommand.Label.class})
public class ReviewCommand implements Runnable {
    @Override
    public void run() {
        new picocli.CommandLine(this).usage(System.out);
    }

    static String actor() {
        return "cli:" + System.getProperty("user.name", "unknown");
    }

    @Component
    @Command(name = "enqueue", description = "Queue judge verdicts from an experiment: failures, borderline scores and a sample.")
    public static class Enqueue implements Callable<Integer> {
        @Parameters(index = "0", description = "Experiment id or baseline name") String experiment;
        @Option(names = {"-c", "--config"}, required = true, description = "The experiment's config (for the judge definitions)") Path config;
        @Option(names = "--sample", defaultValue = "0.2", description = "Share of passing verdicts to queue as a sample") double sample;
        @Option(names = "--band", defaultValue = "0.15", description = "Scores within this distance of 0.5 count as borderline") double band;
        @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

        private final ReviewService reviews;
        private final EvalService eval;
        private final ResultStore store;

        public Enqueue(ReviewService reviews, EvalService eval, ResultStore store) {
            this.reviews = reviews;
            this.eval = eval;
            this.store = store;
        }

        @Override
        public Integer call() throws Exception {
            var p = eval.prepare(config);
            String id = Common.load(store, tenant, experiment).id();
            int n = reviews.enqueue(tenant, actor(), id, p.loaded().config().scorers(), p.loaded().config().judgeOrDefault(), sample, band);
            System.out.println("queued " + n + " item(s) for review from " + id);
            return 0;
        }
    }

    @Component
    @Command(name = "list", description = "List review items.")
    public static class ListItems implements Callable<Integer> {
        @Option(names = "--status", defaultValue = "open", description = "open, labeled or all") String status;
        @Option(names = "--limit", defaultValue = "50") int limit;
        @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

        private final ReviewService reviews;

        public ListItems(ReviewService reviews) {
            this.reviews = reviews;
        }

        @Override
        public Integer call() {
            var items = reviews.queue(tenant, "all".equals(status) ? null : status, limit);
            System.out.printf("%-24s %-26s %-5s %-14s %-6s %-10s %s%n", "ITEM", "CASE", "TRIAL", "SCORER", "JUDGE", "REASON", "STATUS");
            items.forEach(i -> System.out.printf("%-24s %-26s %-5d %-14s %-6s %-10s %s%n", i.id(), i.caseId(), i.trial(), i.scorer(),
                    i.judgePass() ? "pass" : "fail", i.reason(), i.status()));
            return 0;
        }
    }

    @Component
    @Command(name = "show", description = "Show an item with the judge's reasoning and the agent's output.")
    public static class Show implements Callable<Integer> {
        @Parameters(index = "0") String id;
        @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

        private final ReviewService reviews;

        public Show(ReviewService reviews) {
            this.reviews = reviews;
        }

        @Override
        public Integer call() {
            var d = reviews.detail(tenant, id).orElseThrow(() -> new IllegalArgumentException("no review item " + id));
            System.out.println(Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(d));
            return 0;
        }
    }

    @Component
    @Command(name = "label", description = "Record your verdict on an item.")
    public static class Label implements Callable<Integer> {
        @Parameters(index = "0") String id;
        @Parameters(index = "1", description = "pass or fail") String verdict;
        @Option(names = {"-m", "--comment"}) String comment;
        @Option(names = "--as", description = "Reviewer name (default: your OS user)") String as;
        @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

        private final ReviewService reviews;

        public Label(ReviewService reviews) {
            this.reviews = reviews;
        }

        @Override
        public Integer call() {
            if (!verdict.equals("pass") && !verdict.equals("fail")) {
                throw new IllegalArgumentException("verdict must be pass or fail");
            }
            reviews.label(tenant, as == null ? actor() : "cli:" + as, id, verdict.equals("pass"), comment);
            System.out.println("labeled " + id + " " + verdict);
            return 0;
        }
    }
}
