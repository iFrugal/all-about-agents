package com.lazydevs.agents.server.dataset;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.CaseProposalStore;
import com.lazydevs.agents.api.store.CaseProposalStore.Proposal;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.dataset.Dataset;
import com.lazydevs.agents.eval.dataset.DatasetException;
import com.lazydevs.agents.eval.dataset.DatasetLoader;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeRequest;
import com.lazydevs.agents.eval.judge.JudgeResponse;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.privacy.PiiRedactor;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.server.platform.Metering;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.lazydevs.agents.server.service.Workspace;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Synthetic dataset cases with a person in the loop. A model writes new cases modelled on a dataset's own examples
 * (and the person's guidance); they are stored as pending proposals and enter the dataset only when someone approves
 * them, possibly after editing. Approved cases are tagged "synthetic" and the decision is audited.
 */
@Service
public class CaseSuggestions {

    public static final String PROMPT_VERSION = "case-generator/1";
    public static final int MAX_COUNT = 20;
    private static final int MAX_EXAMPLES = 5;
    private static final int MAX_CASE_CHARS = 100_000;
    private static final Pattern JSON_OBJECT = Pattern.compile("\\{[\\s\\S]*}");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** The generator model answered with something that is not a list of cases. */
    public static class GeneratorFailed extends RuntimeException {
        public GeneratorFailed(String message) {
            super(message);
        }
    }

    /** What a generate call produced: the stored proposals and the reasons any suggested case was dropped. */
    public record Generated(List<Proposal> proposals, List<String> dropped) {}

    private final CaseProposalStore store;
    private final Workspace workspace;
    private final JudgeGateway models;
    private final PlatformAudit audit;
    private final Metering metering;
    private final DatasetLoader loader = new DatasetLoader();

    public CaseSuggestions(CaseProposalStore store, Workspace workspace, JudgeGateway models, PlatformAudit audit, Metering metering) {
        this.store = store;
        this.workspace = workspace;
        this.models = models;
        this.audit = audit;
        this.metering = metering;
    }

    /**
     * Asks the generator for cases. The request counts as one agent call of the tenant, with its tokens and cost, and is
     * held to the daily limits. Secrets and personal data are removed from what the model is shown and from what it writes.
     */
    public Generated generate(String tenant, String actor, String dataset, int count, String guidance, JudgeSpec generator) throws IOException {
        if (count < 1 || count > MAX_COUNT) throw new IllegalArgumentException("count must be between 1 and " + MAX_COUNT);
        if (generator == null || generator.provider() == null || generator.model() == null) {
            throw new IllegalArgumentException("a generator model (provider and model) is required");
        }
        if (guidance != null && guidance.length() > 2000) throw new IllegalArgumentException("guidance is limited to 2000 characters");
        String wish = guidance == null || guidance.isBlank() ? null : clean(Json.text(guidance.strip())).asString();
        writable(dataset);
        Dataset d = loader.load(workspace.resolve(dataset));
        List<EvalCase> examples = d.cases().stream().filter(c -> !Dataset.holdout(c)).limit(MAX_EXAMPLES).toList();
        if (examples.isEmpty()) throw new IllegalArgumentException("the dataset has no cases to learn from (holdout cases are never shown to a model)");
        ArrayNode shown = Json.array();
        for (EvalCase c : examples) shown.add(clean(caseJson(c)));

        String system = "You write test cases for evaluating an AI agent. Write new cases in exactly the same JSON shape as the "
                + "examples: an id, an input, expectations and tags. Make them different from the examples and from each "
                + "other: new situations, edge cases and harder variants, with expectations that a careful person would agree "
                + "with. Never copy personal data from the examples. Reply with only a JSON object: {\"cases\": [...]}.";
        String prompt = "## Examples\n" + Json.write(shown) + "\n\n## How many\n" + count + "\n\n"
                + (wish == null ? "" : "## Guidance from the dataset owner\n" + wish + "\n\n")
                + "Reply with {\"cases\": [ ... " + count + " cases ... ]}";
        ObjectNode hints = Json.object();
        hints.put("task", "generate_cases");
        hints.put("count", count);
        hints.set("examples", shown);
        String text = ask(tenant, new JudgeRequest(generator, system, prompt, PROMPT_VERSION, hints));

        Set<String> taken = new HashSet<>();
        d.cases().forEach(c -> taken.add(c.id()));
        store.list(tenant, dataset, CaseProposalStore.PENDING, 500).forEach(p -> taken.add(Json.parse(p.caseJson()).path("id").asString("")));
        List<Proposal> out = new ArrayList<>();
        List<String> dropped = new ArrayList<>();
        Matcher m = JSON_OBJECT.matcher(text == null ? "" : text);
        JsonNode reply;
        try {
            reply = m.find() ? Json.parse(m.group()) : null;
        } catch (RuntimeException e) {
            reply = null;
        }
        if (reply == null || !reply.path("cases").isArray()) {
            throw new GeneratorFailed("the generator's reply was not a JSON object with a cases list");
        }
        int n = 0;
        for (JsonNode raw : reply.get("cases")) {
            if (out.size() >= count) break;
            n++;
            if (!raw.isObject()) {
                dropped.add("case " + n + ": not an object");
                continue;
            }
            ObjectNode c = (ObjectNode) raw.deepCopy();
            String id = c.path("id").asString("");
            if (id.isBlank() || !id.matches("[\\w.:-]{1,120}") || taken.contains(id)) c.put("id", "syn-" + hex(4));
            if (!c.path("tags").isArray()) c.putArray("tags");
            tag((ArrayNode) c.get("tags"));
            String json = Json.write(clean(c));
            String problem = check(json);
            if (problem != null) {
                dropped.add("case " + n + ": " + problem);
                continue;
            }
            taken.add(Json.parse(json).path("id").asString());
            Proposal p = new Proposal("prop_" + hex(8), dataset, json, CaseProposalStore.PENDING, generator.id(),
                    wish, actor, null, null, null, null);
            store.add(tenant, p);
            out.add(store.find(tenant, p.id()).orElse(p));
        }
        audit.record(tenant, actor, "dataset.suggest", dataset, Json.object().put("generator", generator.id())
                .put("asked", count).put("proposed", out.size()).put("dropped", dropped.size()));
        return new Generated(out, dropped);
    }

    private String ask(String tenant, JudgeRequest request) {
        metering.check(tenant, 1);
        JudgeResponse r;
        try {
            r = ScopedValue.where(LlmCallContext.TENANT, tenant).call(() -> models.complete(request));
        } catch (IllegalStateException e) {
            metering.recordAgentCall(tenant, Usage.ZERO, false);
            throw new GeneratorFailed("the generator model did not answer: " + e.getMessage());
        }
        // A gateway that does not say what a call used leaves its cost unknown, not free.
        metering.recordAgentCall(tenant, r.usage() == null ? Usage.unpriced(0, 0) : r.usage(), false);
        return r.text();
    }

    /** Without secrets and personal data. Secrets go first, as in the stored traces. */
    private static JsonNode clean(JsonNode n) {
        return PiiRedactor.all().redact(SecretRedactor.global().redact(n));
    }

    /** Appends the case (the edited one if given) to the dataset and marks the proposal approved. */
    public synchronized Proposal approve(String tenant, String actor, String id, JsonNode edited) throws IOException {
        Proposal p = pending(tenant, id);
        String json = edited == null || edited.isNull() ? p.caseJson() : Json.write(clean(edited));
        String problem = check(json);
        if (problem != null) throw new IllegalArgumentException(problem);
        ObjectNode c = (ObjectNode) Json.parse(json);
        tag((ArrayNode) (c.path("tags").isArray() ? c.get("tags") : c.putArray("tags")));
        json = Json.write(c);
        Path file = writable(p.dataset());
        Dataset d = loader.load(workspace.resolve(p.dataset()));
        String caseId = c.path("id").asString();
        if (d.cases().stream().anyMatch(e -> e.id().equals(caseId))) {
            throw new IllegalArgumentException("the dataset already has a case " + caseId + "; give this one another id");
        }
        if (!store.decide(tenant, id, CaseProposalStore.APPROVED, json, actor, null)) {
            throw new IllegalStateException("someone else has already decided this proposal");
        }
        String existing = Files.readString(file, StandardCharsets.UTF_8);
        String prefix = existing.isEmpty() || existing.endsWith("\n") ? "" : "\n";
        Files.writeString(file, prefix + json + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        audit.record(tenant, actor, "dataset.case.approve", p.dataset(), Json.object().put("proposal", id).put("case", caseId)
                .put("edited", edited != null && !edited.isNull()).put("suggestedBy", p.actor()));
        return store.find(tenant, id).orElseThrow();
    }

    public Proposal reject(String tenant, String actor, String id, String note) {
        pending(tenant, id);
        if (note != null && note.length() > 4000) throw new IllegalArgumentException("note is limited to 4000 characters");
        String clean = note == null || note.isBlank() ? null : clean(Json.text(note.strip())).asString();
        if (!store.decide(tenant, id, CaseProposalStore.REJECTED, null, actor, clean)) {
            throw new IllegalStateException("someone else has already decided this proposal");
        }
        audit.record(tenant, actor, "dataset.case.reject", id, Json.object().put("proposal", id));
        return store.find(tenant, id).orElseThrow();
    }

    public List<Proposal> list(String tenant, String dataset, String status, int limit) {
        return store.list(tenant, dataset, status, Math.max(1, Math.min(limit, 500)));
    }

    private Proposal pending(String tenant, String id) {
        Proposal p = store.find(tenant, id).orElseThrow(() -> new java.util.NoSuchElementException("no proposal " + id));
        if (!CaseProposalStore.PENDING.equals(p.status())) throw new IllegalStateException("this proposal was already " + p.status());
        return p;
    }

    private Path writable(String dataset) throws IOException {
        if (dataset == null || !dataset.endsWith(".jsonl")) {
            throw new IllegalArgumentException("suggested cases go into a JSONL dataset in the workspace (a path ending in .jsonl)");
        }
        workspace.resolve(dataset);
        return workspace.resolveForWrite(dataset, ".jsonl");
    }

    /** Null when the JSON is one valid dataset case, else the problem. */
    private String check(String json) {
        if (json.length() > MAX_CASE_CHARS) return "the case is larger than " + MAX_CASE_CHARS + " characters";
        JsonNode node;
        try {
            node = Json.parse(json);
        } catch (RuntimeException e) {
            return "not valid JSON";
        }
        if (!node.isObject()) return "a case must be a JSON object";
        if (!node.path("expectations").isObject() || node.get("expectations").isEmpty()) return "a case needs at least one expectation";
        if (node.path("tags").isArray()) {
            for (JsonNode t : node.get("tags")) if (Dataset.HOLDOUT.equals(t.asString(""))) return "a suggested case cannot be a holdout case";
        }
        try {
            loader.fromJsonl("check", Json.write(node));
        } catch (DatasetException e) {
            return String.join("; ", e.problems());
        } catch (RuntimeException e) {
            return String.valueOf(e.getMessage());
        }
        return null;
    }

    private static void tag(ArrayNode tags) {
        for (int i = tags.size() - 1; i >= 0; i--) {
            if ("needs-review".equals(tags.get(i).asString(""))) tags.remove(i);
        }
        boolean has = false;
        for (JsonNode t : tags) has |= "synthetic".equals(t.asString(""));
        if (!has) tags.add("synthetic");
    }

    static ObjectNode caseJson(EvalCase c) {
        ObjectNode o = Json.object();
        o.put("id", c.id());
        o.set("input", c.input());
        ObjectNode e = o.putObject("expectations");
        c.expectations().forEach(e::set);
        ArrayNode tags = o.putArray("tags");
        c.tags().forEach(tags::add);
        return o;
    }

    private static String hex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
