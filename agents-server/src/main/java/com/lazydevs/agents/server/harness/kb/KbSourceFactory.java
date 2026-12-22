package com.lazydevs.agents.server.harness.kb;

import java.io.IOException;
import java.util.Set;

import com.lazydevs.agents.runtime.kb.KbSource;
import tools.jackson.databind.JsonNode;

/**
 * Builds a knowledge-base source from its stored type and options. "folder" (a folder inside the workspace) ships
 * built in; SharePoint, Google Docs, Git or a customer's own index register more beans with their own type.
 */
public interface KbSourceFactory {

    String type();

    /** Checks the options before a knowledge base is saved; throws IllegalArgumentException with a clear reason. */
    default void validate(JsonNode options) throws IOException {
        create(options, Set.of());
    }

    KbSource create(JsonNode options, Set<String> access) throws IOException;
}
