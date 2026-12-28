package com.lazydevs.agents.runtime.kb;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The built-in {@link KbIndex}: in memory, BM25 plus vectors from the injected {@link Embedder}, fused with
 * reciprocal rank fusion (k = 60). Fine for one node and small corpora; Azure AI Search or OpenSearch implement
 * the same interface for production.
 */
public final class InMemoryKbIndex implements KbIndex {

    private final String name;
    private final Chunker chunker;
    private final Embedder embedder;
    private final Bm25Index bm25 = new Bm25Index();
    private final List<Chunk> chunks = new ArrayList<>();
    private final List<float[]> vectors = new ArrayList<>();
    private final Map<String, String> versions = new HashMap<>();

    public InMemoryKbIndex(String name, Chunker chunker, Embedder embedder) {
        this.name = name;
        this.chunker = chunker;
        this.embedder = embedder;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public synchronized int ingest(KbSource source) throws IOException {
        int added = 0;
        for (Document d : source.load()) {
            if (d.version() != null && d.version().equals(versions.get(d.id()))) continue;
            if (versions.containsKey(d.id())) {
                throw new IllegalStateException("document " + d.id() + " changed; rebuild the index to replace it");
            }
            add(d);
            added++;
        }
        return added;
    }

    public synchronized void add(Document d) {
        versions.put(d.id(), d.version());
        for (Chunk c : chunker.chunk(d)) {
            chunks.add(c);
            vectors.add(embedder.embed(c.title() + "\n" + c.text()));
            bm25.add(c);
        }
    }

    @Override
    public synchronized int size() {
        return chunks.size();
    }

    @Override
    public synchronized boolean limitedFor(Set<String> groups) {
        boolean limited = false;
        for (Chunk c : chunks) {
            if (c.access().isEmpty()) continue;
            if (c.visibleTo(groups)) return false;
            limited = true;
        }
        return limited;
    }

    @Override
    public synchronized List<Result> search(String query, int k, Mode mode, Set<String> groups) {
        int pool = Math.max(k * 4, 20);
        Map<String, Chunk> byId = new LinkedHashMap<>();
        Map<String, Map<String, Integer>> ranks = new HashMap<>();
        if (mode != Mode.VECTOR) {
            var hits = bm25.search(query, pool, c -> c.visibleTo(groups));
            for (int i = 0; i < hits.size(); i++) {
                byId.put(hits.get(i).chunk().id(), hits.get(i).chunk());
                ranks.computeIfAbsent(hits.get(i).chunk().id(), x -> new HashMap<>()).put("bm25", i + 1);
            }
        }
        if (mode != Mode.BM25) {
            float[] q = embedder.embed(query);
            List<int[]> scored = new ArrayList<>();
            List<Double> sims = new ArrayList<>();
            for (int i = 0; i < chunks.size(); i++) {
                if (!chunks.get(i).visibleTo(groups)) continue;
                double s = 0;
                float[] v = vectors.get(i);
                for (int j = 0; j < v.length; j++) s += v[j] * q[j];
                scored.add(new int[] {i});
                sims.add(s);
            }
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < scored.size(); i++) order.add(i);
            order.sort(Comparator.comparingDouble(sims::get).reversed());
            for (int r = 0; r < Math.min(pool, order.size()); r++) {
                if (sims.get(order.get(r)) <= 0) break;
                Chunk c = chunks.get(scored.get(order.get(r))[0]);
                byId.put(c.id(), c);
                ranks.computeIfAbsent(c.id(), x -> new HashMap<>()).put("vector", r + 1);
            }
        }
        List<Result> out = new ArrayList<>();
        for (var e : byId.entrySet()) {
            double s = 0;
            for (int rank : ranks.get(e.getKey()).values()) s += 1.0 / (60 + rank);
            out.add(new Result(e.getValue(), s, ranks.get(e.getKey())));
        }
        out.sort(Comparator.comparingDouble(Result::score).reversed());
        return out.subList(0, Math.min(k, out.size()));
    }
}
