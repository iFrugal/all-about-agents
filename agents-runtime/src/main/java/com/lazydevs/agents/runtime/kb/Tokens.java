package com.lazydevs.agents.runtime.kb;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class Tokens {
    private Tokens() {}

    static final Set<String> STOP = Set.of("a", "an", "the", "and", "or", "of", "to", "in", "on", "for", "is", "are", "was", "be",
            "it", "this", "that", "with", "as", "at", "by", "from", "i", "you", "we", "my", "your", "can", "do", "how", "what");

    static List<String> of(String text) {
        List<String> out = new ArrayList<>();
        for (String t : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (t.length() > 1 && !STOP.contains(t)) {
                out.add(t.length() > 5 && t.endsWith("s") ? t.substring(0, t.length() - 1) : t);
            }
        }
        return out;
    }
}
