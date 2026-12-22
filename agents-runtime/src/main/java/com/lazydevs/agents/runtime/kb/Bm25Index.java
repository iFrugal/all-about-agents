package com.lazydevs.agents.runtime.kb;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Okapi BM25 (k1 1.2, b 0.75) over chunk text and title. In memory; an index backend replaces it at scale. */
public final class Bm25Index {

    private final List<Chunk> chunks = new ArrayList<>();
    private final List<Map<String, Integer>> tf = new ArrayList<>();
    private final List<Integer> len = new ArrayList<>();
    private final Map<String, Integer> df = new HashMap<>();
    private long totalLen;

    public synchronized void add(Chunk c) {
        Map<String, Integer> counts = new HashMap<>();
        List<String> toks = Tokens.of(c.title() + " " + c.text());
        toks.forEach(t -> counts.merge(t, 1, Integer::sum));
        counts.keySet().forEach(t -> df.merge(t, 1, Integer::sum));
        chunks.add(c);
        tf.add(counts);
        len.add(toks.size());
        totalLen += toks.size();
    }

    public record Hit(Chunk chunk, double score) {}

    public synchronized List<Hit> search(String query, int k, java.util.function.Predicate<Chunk> visible) {
        List<String> q = Tokens.of(query);
        int n = chunks.size();
        if (n == 0 || q.isEmpty()) return List.of();
        double avg = (double) totalLen / n;
        List<Hit> hits = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (!visible.test(chunks.get(i))) continue;
            double s = 0;
            for (String t : q) {
                Integer f = tf.get(i).get(t);
                if (f == null) continue;
                double idf = Math.log(1 + (n - df.get(t) + 0.5) / (df.get(t) + 0.5));
                s += idf * (f * 2.2) / (f + 1.2 * (0.25 + 0.75 * len.get(i) / avg));
            }
            if (s > 0) hits.add(new Hit(chunks.get(i), s));
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        return hits.subList(0, Math.min(k, hits.size()));
    }

    public synchronized int size() {
        return chunks.size();
    }
}
