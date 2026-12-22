package com.lazydevs.agents.eval.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SecretRedactor;
import tools.jackson.databind.JsonNode;

/**
 * Loads an experiment config from YAML or JSON.
 *
 * <p>Secrets never live in the file: a value of the form {@code ${env:NAME}} is read from the environment
 * at load time and registered with the redactor, so it cannot reach traces, reports or logs.
 * The config hash is computed over the file text before substitution, so rotating a key does not
 * look like a change to the experiment.
 */
public final class ConfigLoader {

    private static final Pattern ENV = Pattern.compile("\\$\\{env:([A-Za-z_][A-Za-z0-9_]*)(?::-([^}]*))?}");

    private final Function<String, String> env;
    private final SecretRedactor redactor;

    public ConfigLoader(Function<String, String> env, SecretRedactor redactor) {
        this.env = env;
        this.redactor = redactor;
    }

    public ConfigLoader() {
        this(System::getenv, SecretRedactor.global());
    }

    public record Loaded(ExperimentConfig config, String configHash, Path baseDir) {
        public Path resolve(String relative) {
            Path p = Path.of(relative);
            return p.isAbsolute() ? p : baseDir.resolve(p).normalize();
        }
    }

    public Loaded load(Path file) throws IOException {
        String raw = Files.readString(file);
        Path base = file.toAbsolutePath().getParent();
        return parse(raw, base);
    }

    public Loaded parse(String raw, Path baseDir) {
        JsonNode rawTree = Json.YAML.readTree(raw);
        String hash = Json.contentHash(rawTree);
        String substituted = substitute(raw);
        ExperimentConfig cfg = Json.YAML.readValue(substituted, ExperimentConfig.class);
        validate(cfg);
        return new Loaded(cfg, hash, baseDir);
    }

    String substitute(String raw) {
        Matcher m = ENV.matcher(raw);
        StringBuilder sb = new StringBuilder();
        List<String> missing = new ArrayList<>();
        while (m.find()) {
            String value = env.apply(m.group(1));
            if (value == null) {
                value = m.group(2);
            } else if (value.length() >= 8) {
                redactor.register(value);
            }
            if (value == null) {
                missing.add(m.group(1));
                value = "";
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        m.appendTail(sb);
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Missing environment variables: " + String.join(", ", missing));
        }
        return sb.toString();
    }

    static void validate(ExperimentConfig cfg) {
        List<String> problems = new ArrayList<>();
        if (cfg.name() == null || cfg.name().isBlank()) {
            problems.add("name is required");
        }
        if (cfg.dataset() == null || cfg.dataset().isBlank()) {
            problems.add("dataset is required");
        }
        if (cfg.target() == null || cfg.target().type() == null) {
            problems.add("target.type is required");
        }
        if (cfg.scorers().isEmpty()) {
            problems.add("at least one scorer is required");
        }
        Map<String, Long> names = cfg.scorers().stream()
                .collect(java.util.stream.Collectors.groupingBy(ScorerSpec::effectiveName,
                        java.util.stream.Collectors.counting()));
        names.forEach((n, c) -> {
            if (c > 1) {
                problems.add("scorer name '" + n + "' is used " + c + " times");
            }
        });
        for (ScorerSpec s : cfg.scorers()) {
            if (s.type() == null) {
                problems.add("scorer '" + s.name() + "' has no type");
            }
            if (s.effectiveWeight() < 0) {
                problems.add("scorer '" + s.effectiveName() + "' has a negative weight");
            }
        }
        double pt = cfg.passThresholdOrDefault();
        double et = cfg.experimentThresholdOrDefault();
        if (pt < 0 || pt > 1 || et < 0 || et > 1) {
            problems.add("thresholds must be between 0 and 1");
        }
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("Invalid experiment config: " + String.join("; ", problems));
        }
    }
}
