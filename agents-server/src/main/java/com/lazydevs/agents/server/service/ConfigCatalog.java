package com.lazydevs.agents.server.service;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.eval.json.Json;
import tools.jackson.databind.JsonNode;

/**
 * The eval configs in the workspace, so a UI can offer them by name instead of asking for a path. Files are read
 * as plain YAML: environment references are left unresolved, so no secret is loaded or returned. Hidden folders
 * and symlinks are skipped.
 */
@Component
public class ConfigCatalog {

    private static final int MAX_DEPTH = 5;
    private static final int MAX_CONFIGS = 200;
    private static final long MAX_BYTES = 256 * 1024;

    public record ScorerRow(String name, String type, double weight, boolean gate) {}

    /** {@code agent} is set when the config evaluates an agent defined on this platform (target type "agent"). */
    public record ConfigRow(String path, String name, String dataset, String targetType, String agent, int trials, List<ScorerRow> scorers) {}

    private final Workspace workspace;

    public ConfigCatalog(Workspace workspace) {
        this.workspace = workspace;
    }

    public List<ConfigRow> list() throws IOException {
        Path root = workspace.root();
        List<ConfigRow> out = new ArrayList<>();
        Files.walkFileTree(root, EnumSet.noneOf(java.nio.file.FileVisitOption.class), MAX_DEPTH, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                boolean skip = !dir.equals(root) && (name.startsWith(".") || name.equals("node_modules") || name.equals("target"));
                return skip ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                String name = file.getFileName().toString();
                if (attrs.isRegularFile() && attrs.size() <= MAX_BYTES && (name.endsWith(".yaml") || name.endsWith(".yml"))) {
                    ConfigRow row = read(root, file);
                    if (row != null) out.add(row);
                }
                return out.size() >= MAX_CONFIGS ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        out.sort(Comparator.comparing(ConfigRow::path));
        return out;
    }

    /** Null when the file is not an eval config: it must name a dataset, a target and scorers. */
    private static ConfigRow read(Path root, Path file) {
        try {
            JsonNode n = Json.YAML.readTree(Files.readString(file));
            if (!n.path("dataset").isString() || !n.path("target").isObject() || !n.path("scorers").isArray()) {
                return null;
            }
            List<ScorerRow> scorers = new ArrayList<>();
            for (JsonNode s : n.path("scorers")) {
                String type = s.path("type").asString("");
                scorers.add(new ScorerRow(s.path("name").asString(type), type, s.path("weight").asDouble(1.0), s.path("gate").asBoolean(false)));
            }
            String path = root.relativize(file).toString().replace('\\', '/');
            return new ConfigRow(path, n.path("name").asString(path), n.path("dataset").asString(), n.at("/target/type").asString(""),
                    n.at("/target/options/agent").asString(null), n.path("trials").asInt(1), scorers);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
