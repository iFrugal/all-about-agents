package com.lazydevs.agents.server.service;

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

    public Workspace(@Value("${agents.workspace}") String root) throws IOException {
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

    /**
     * A file the API may create or append to: inside the workspace after resolving its folder's real path,
     * with the given extension, and not a symlink.
     */
    public Path resolveForWrite(String relative, String extension) throws IOException {
        if (relative == null || relative.isBlank() || relative.indexOf('\0') >= 0 || !relative.endsWith(extension)) {
            throw new IllegalArgumentException("a " + extension + " path inside the workspace is required");
        }
        Path p = root.resolve(relative).normalize();
        Path parent = p.getParent();
        if (!p.startsWith(root) || parent == null || !Files.isDirectory(parent) || !parent.toRealPath().startsWith(root)
                || Files.isSymbolicLink(p) || (Files.exists(p) && !Files.isRegularFile(p))) {
            throw new IllegalArgumentException("path is not a writable file inside the workspace");
        }
        return parent.toRealPath().resolve(p.getFileName());
    }

    public Path root() {
        return root;
    }
}
