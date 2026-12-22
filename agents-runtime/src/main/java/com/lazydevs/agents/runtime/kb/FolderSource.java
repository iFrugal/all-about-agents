package com.lazydevs.agents.runtime.kb;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import com.lazydevs.agents.eval.json.Json;

/** Markdown and text files under a folder. Symlinks are not followed, so the source cannot leave its folder. */
public final class FolderSource implements KbSource {

    private final Path root;
    private final Set<String> access;

    public FolderSource(Path root, Set<String> access) throws IOException {
        this.root = root.toRealPath();
        this.access = access;
    }

    @Override
    public String name() {
        return "folder:" + root.getFileName();
    }

    @Override
    public List<Document> load() throws IOException {
        List<Document> out = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.filter(Files::isRegularFile).filter(f -> !Files.isSymbolicLink(f))
                    .filter(f -> f.toString().endsWith(".md") || f.toString().endsWith(".txt")).sorted().toList()) {
                if (Files.size(p) > 2_000_000) {
                    continue;
                }
                String text = Files.readString(p);
                String rel = root.relativize(p).toString();
                String title = text.lines().filter(l -> l.startsWith("# ")).findFirst().map(l -> l.substring(2).strip()).orElse(rel);
                out.add(new Document(rel, title, text, access, Json.sha256(text).substring(0, 16)));
            }
        }
        return out;
    }
}
