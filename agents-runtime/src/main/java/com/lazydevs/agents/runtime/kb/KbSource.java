package com.lazydevs.agents.runtime.kb;

import java.io.IOException;
import java.util.List;

/**
 * Where documents come from. The folder source ships here; Google Docs, SharePoint and Git sources implement
 * the same interface with their own credentials, outside this module. A source returns each document's
 * version so unchanged documents are not re-indexed.
 */
public interface KbSource {
    String name();

    List<Document> load() throws IOException;
}
