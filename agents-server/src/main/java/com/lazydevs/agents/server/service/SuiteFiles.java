package com.lazydevs.agents.server.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.config.ConfigLoader;
import com.lazydevs.agents.eval.config.ExperimentConfig;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.server.tenancy.PlatformAudit;

/**
 * Eval suites edited from the UI. A suite saved here is checked like any config, and it may not do what only a
 * person with access to the workspace files should decide: run a shell command (the {@code command} scorer), call an
 * arbitrary HTTP endpoint (the {@code http} target), or read environment variables ({@code ${env:...}}). A save names
 * the version it replaces, so two people cannot silently overwrite each other.
 */
@Component
public class SuiteFiles {

    public static final int MAX_BYTES = 256 * 1024;
    static final Set<String> FILE_ONLY_SCORERS = Set.of("command");
    static final Set<String> FILE_ONLY_TARGETS = Set.of("http");
    private static final Pattern ENV = Pattern.compile("\\$\\{env:");

    /** {@code hash} identifies this version of the file; send it back when saving. */
    public record Source(String path, String yaml, String hash) {}

    /** Someone saved the file since it was read, or a new suite's path is taken. */
    public static class Conflict extends RuntimeException {
        public Conflict(String message) {
            super(message);
        }
    }

    private final Workspace workspace;
    private final PlatformAudit audit;

    public SuiteFiles(Workspace workspace, PlatformAudit audit) {
        this.workspace = workspace;
        this.audit = audit;
    }

    public Source read(String path) throws IOException {
        Path file = suitePath(path);
        if (!Files.isRegularFile(file)) throw new java.util.NoSuchElementException("no suite " + path);
        String text = Files.readString(file, StandardCharsets.UTF_8);
        return new Source(path, SecretRedactor.global().redact(text), Json.sha256(text));
    }

    /** @param baseHash the hash read with the file, or null for a new suite */
    public synchronized Source save(String tenant, String actor, String path, String yaml, String baseHash) throws IOException {
        if (yaml == null || yaml.isBlank()) throw new IllegalArgumentException("the suite is empty");
        if (yaml.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw new IllegalArgumentException("a suite is limited to 256 KB");
        Path file = suitePath(path);
        boolean exists = Files.exists(file);
        if (exists) {
            String current = Files.readString(file, StandardCharsets.UTF_8);
            if (baseHash == null) throw new Conflict("a file " + path + " already exists; open it to edit it");
            if (!Json.sha256(current).equals(baseHash)) throw new Conflict("someone changed " + path + " since you opened it; reload it and apply your edits again");
            List<String> was = fileOnly(current);
            if (!was.isEmpty()) throw new IllegalArgumentException("this suite uses " + String.join(", ", was) + ", so it can only be changed in the workspace files");
        } else if (baseHash != null) {
            throw new Conflict(path + " was deleted since you opened it");
        }
        List<String> problems = fileOnly(yaml);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("a suite saved here cannot use " + String.join(", ", problems) + "; those are set in the workspace files");
        }
        ConfigLoader.Loaded loaded;
        try {
            loaded = new ConfigLoader(name -> null, SecretRedactor.global()).parse(yaml, file.getParent());
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not a valid suite: " + firstLine(e.getMessage()));
        }
        ExperimentConfig cfg = loaded.config();
        String dataset = workspace.root().relativize(loaded.resolve(cfg.dataset())).toString();
        try {
            workspace.resolve(dataset);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("dataset " + cfg.dataset() + " is not a file in the workspace");
        }
        Path tmp = Files.createTempFile(file.getParent(), ".suite-", ".tmp");
        try {
            Files.writeString(tmp, yaml, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
        audit.record(tenant, actor, exists ? "suite.update" : "suite.create", path, Json.object().put("name", cfg.name()).put("hash", Json.sha256(yaml)));
        return new Source(path, yaml, Json.sha256(yaml));
    }

    private Path suitePath(String path) throws IOException {
        if (path == null || !(path.endsWith(".yaml"))) throw new IllegalArgumentException("a suite is a .yaml file in the workspace");
        return workspace.resolveForWrite(path, ".yaml");
    }

    /** What the text uses that only the workspace files may use. */
    static List<String> fileOnly(String yaml) {
        List<String> out = new ArrayList<>();
        if (ENV.matcher(yaml).find()) out.add("environment variables (${env:...})");
        try {
            var n = Json.YAML.readTree(yaml);
            for (var s : n.path("scorers")) {
                if (FILE_ONLY_SCORERS.contains(s.path("type").asString(""))) out.add("the " + s.path("type").asString() + " scorer");
            }
            String target = n.at("/target/type").asString("");
            if (FILE_ONLY_TARGETS.contains(target)) out.add("the " + target + " target");
        } catch (RuntimeException e) {
            // Not YAML: the config check reports it.
        }
        return out;
    }

    private static String firstLine(String s) {
        return s == null ? "" : s.lines().findFirst().orElse("");
    }

}
