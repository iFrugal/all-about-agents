package com.lazydevs.agents.eval.dataset;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.EvalCase;
import tools.jackson.databind.JsonNode;

/**
 * Loads cases from CSV, JSON (an array) or JSONL.
 *
 * <p>Case shape: {@code id}, {@code input}, {@code expectations} (scorer name to ground truth), {@code tags}.
 * A top-level {@code expected} field is shorthand for {@code expectations.expected}, which the
 * deterministic scorers read when they have no expectation of their own.
 *
 * <p>CSV columns: {@code id}, {@code input}, {@code expected}, {@code tags} (separated by "|"), and any
 * {@code expect.<scorer>} column. Cell values that look like JSON are parsed as JSON.
 */
public final class DatasetLoader {

    public Dataset load(Path file) throws IOException {
        String fileName = file.getFileName().toString();
        String name = fileName.replaceFirst("\\.[^.]+$", "");
        String text = Files.readString(file);
        String lower = fileName.toLowerCase();
        try {
            if (lower.endsWith(".csv")) {
                return fromCsv(name, text);
            }
            if (lower.endsWith(".jsonl") || lower.endsWith(".ndjson")) {
                return fromJsonl(name, text);
            }
            if (lower.endsWith(".json")) {
                return fromJson(name, text);
            }
        } catch (DatasetException e) {
            throw new DatasetException("Dataset " + fileName, e.problems());
        }
        throw new IllegalArgumentException("Unsupported dataset format: " + fileName + " (use .csv, .json or .jsonl)");
    }

    public Dataset fromJsonl(String name, String text) {
        List<String> problems = new ArrayList<>();
        List<EvalCase> cases = new ArrayList<>();
        String[] lines = text.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.isEmpty() || line.startsWith("//")) {
                continue;
            }
            int lineNo = i + 1;
            try {
                cases.add(toCase(Json.parse(line), "line " + lineNo, problems));
            } catch (RuntimeException e) {
                problems.add("line " + lineNo + ": invalid JSON (" + firstLine(e.getMessage()) + ")");
            }
        }
        return finish(name, cases, problems);
    }

    public Dataset fromJson(String name, String text) {
        JsonNode root;
        try {
            root = Json.parse(text);
        } catch (RuntimeException e) {
            throw new DatasetException(List.of("invalid JSON: " + firstLine(e.getMessage())));
        }
        JsonNode items = root.isArray() ? root : root.path("cases");
        if (!items.isArray()) {
            throw new DatasetException(List.of("expected a JSON array of cases or an object with a 'cases' array"));
        }
        List<String> problems = new ArrayList<>();
        List<EvalCase> cases = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            cases.add(toCase(items.get(i), "item " + (i + 1), problems));
        }
        return finish(name, cases, problems);
    }

    public Dataset fromCsv(String name, String text) {
        List<CsvParser.Row> rows = CsvParser.parse(text);
        List<String> problems = new ArrayList<>();
        if (rows.isEmpty()) {
            throw new DatasetException(List.of("line 1: the file is empty"));
        }
        List<String> header = rows.get(0).cells().stream().map(String::strip).toList();
        int inputCol = header.indexOf("input");
        if (inputCol < 0) {
            throw new DatasetException(List.of("line 1: header needs an 'input' column, found " + header));
        }
        List<EvalCase> cases = new ArrayList<>();
        for (int r = 1; r < rows.size(); r++) {
            CsvParser.Row row = rows.get(r);
            if (row.cells().size() == 1 && row.cells().get(0).isBlank()) {
                continue;
            }
            if (row.cells().size() != header.size()) {
                problems.add("line " + row.line() + ": expected " + header.size() + " columns, found "
                        + row.cells().size());
                continue;
            }
            var obj = Json.object();
            Map<String, JsonNode> expectations = new LinkedHashMap<>();
            for (int c = 0; c < header.size(); c++) {
                String col = header.get(c);
                String cell = row.cells().get(c);
                switch (col) {
                    case "id" -> obj.put("id", cell.strip());
                    case "input" -> obj.set("input", Json.parseLenient(cell));
                    case "tags" -> {
                        var arr = Json.array();
                        for (String t : cell.split("\\|")) {
                            if (!t.isBlank()) {
                                arr.add(t.strip());
                            }
                        }
                        obj.set("tags", arr);
                    }
                    case "expected" -> {
                        if (!cell.isEmpty()) {
                            expectations.put("expected", Json.parseLenient(cell));
                        }
                    }
                    default -> {
                        if (col.startsWith("expect.") && !cell.isEmpty()) {
                            expectations.put(col.substring("expect.".length()), Json.parseLenient(cell));
                        }
                    }
                }
            }
            var exp = Json.object();
            expectations.forEach(exp::set);
            obj.set("expectations", exp);
            cases.add(toCase(obj, "line " + row.line(), problems));
        }
        return finish(name, cases, problems);
    }

    private EvalCase toCase(JsonNode node, String where, List<String> problems) {
        if (!node.isObject()) {
            problems.add(where + ": a case must be a JSON object");
            return null;
        }
        if (!node.has("input") || node.get("input").isNull()) {
            problems.add(where + ": missing 'input'");
            return null;
        }
        String id = node.path("id").asString("");
        Map<String, JsonNode> expectations = new LinkedHashMap<>();
        JsonNode exp = node.path("expectations");
        if (exp.isObject()) {
            for (Map.Entry<String, JsonNode> e : exp.properties()) {
                expectations.put(e.getKey(), e.getValue());
            }
        } else if (!exp.isMissingNode()) {
            problems.add(where + ": 'expectations' must be an object keyed by scorer name");
        }
        if (node.has("expected")) {
            expectations.putIfAbsent("expected", node.get("expected"));
        }
        List<String> tags = new ArrayList<>();
        node.path("tags").forEach(t -> tags.add(t.asString()));
        return new EvalCase(id, node.get("input"), expectations, tags);
    }

    private Dataset finish(String name, List<EvalCase> raw, List<String> problems) {
        List<EvalCase> cases = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int n = 0;
        for (EvalCase c : raw) {
            n++;
            if (c == null) {
                continue;
            }
            // Cases without an id get one derived from their input, so comparisons survive reordering.
            String id = c.id().isBlank() ? "c-" + Json.contentHash(c.input()).substring(0, 10) : c.id();
            if (!seen.add(id)) {
                problems.add("case " + n + ": duplicate id '" + id + "'");
                continue;
            }
            cases.add(new EvalCase(id, c.input(), c.expectations(), c.tags()));
        }
        if (!problems.isEmpty()) {
            throw new DatasetException(problems);
        }
        if (cases.isEmpty()) {
            throw new DatasetException(List.of("the dataset has no cases"));
        }
        return new Dataset(name, Json.contentHash(cases), cases);
    }

    private static String firstLine(String s) {
        if (s == null) {
            return "parse error";
        }
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }
}
