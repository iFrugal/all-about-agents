package com.lazydevs.agents.server.harness.kb;

import com.lazydevs.agents.api.kb.KbSourceFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.service.Workspace;
import com.lazydevs.agents.runtime.kb.FolderSource;
import com.lazydevs.agents.runtime.kb.KbSource;
import tools.jackson.databind.JsonNode;

/** Source type "folder": options.folder, a directory inside the workspace (paths outside it are refused). */
@Component
public class FolderKbSourceFactory implements KbSourceFactory {

    private final Workspace workspace;

    public FolderKbSourceFactory(Workspace workspace) {
        this.workspace = workspace;
    }

    @Override public String type() { return "folder"; }

    @Override
    public KbSource create(JsonNode options, Set<String> access) throws IOException {
        String folder = options.path("folder").asString(null);
        if (folder == null || folder.isBlank()) throw new IllegalArgumentException("a folder source needs options.folder");
        var dir = workspace.resolve(folder);
        if (!Files.isDirectory(dir)) throw new IllegalArgumentException("folder must be a directory inside the workspace");
        return new FolderSource(dir, access);
    }
}
