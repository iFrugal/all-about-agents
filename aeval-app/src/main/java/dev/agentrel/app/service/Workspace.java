package dev.agentrel.app.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The folder API requests may read configs and datasets from. Paths are resolved, normalized and checked
 * after following symlinks, so "../" and links cannot reach files outside it (path traversal).
 */
@Component
public class Workspace {

    private final Path root;

    public Workspace(@Value("${aeval.workspace}") String root) throws IOException {
        this.root = Path.of(root).toAbsolutePath().normalize().toRealPath();
    }

    public Path resolve(String relative) throws IOException {
        if (relative == null || relative.isBlank() || relative.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("a path inside the workspace is required");
        }
        Path p = root.resolve(relative).normalize();
        if (!p.startsWith(root) || !Files.exists(p) || !p.toRealPath().startsWith(root)) {
            throw new IllegalArgumentException("path is not a file inside the workspace");
        }
        return p;
    }

    public Path root() {
        return root;
    }
}
