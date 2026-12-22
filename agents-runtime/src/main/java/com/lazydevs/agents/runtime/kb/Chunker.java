package com.lazydevs.agents.runtime.kb;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a document on paragraph boundaries into chunks of up to {@code maxChars}, carrying the last paragraph
 * over as overlap so an answer that spans a boundary is still found. Each chunk keeps the document title, which
 * helps both keyword and vector retrieval.
 */
public final class Chunker {

    private final int maxChars;

    public Chunker(int maxChars) {
        this.maxChars = maxChars;
    }

    public List<Chunk> chunk(Document d) {
        List<Chunk> out = new ArrayList<>();
        String[] paras = d.text().split("\\n\\s*\\n");
        StringBuilder cur = new StringBuilder();
        String last = "";
        int n = 0;
        for (String raw : paras) {
            String p = raw.strip();
            if (p.isEmpty()) continue;
            if (cur.length() > 0 && cur.length() + p.length() > maxChars) {
                out.add(new Chunk(d.id() + "#" + n++, d.id(), d.title(), cur.toString(), d.access()));
                cur = new StringBuilder(last.length() < maxChars / 2 ? last : "");
            }
            if (cur.length() > 0) cur.append("\n\n");
            cur.append(p.length() > maxChars ? p.substring(0, maxChars) : p);
            last = p;
        }
        if (cur.length() > 0) {
            out.add(new Chunk(d.id() + "#" + n, d.id(), d.title(), cur.toString(), d.access()));
        }
        return out;
    }
}
