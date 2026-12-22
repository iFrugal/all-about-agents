package com.lazydevs.agents.runtime.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.runtime.kb.Document;
import com.lazydevs.agents.runtime.kb.KbIndex;
import com.lazydevs.agents.runtime.kb.KbSource;

/** What every {@link KbIndex} must do. Azure AI Search or OpenSearch indexes pass by extending this class. */
public abstract class KbIndexContract {

    protected abstract KbIndex newIndex(String name);

    static KbSource source(List<Document> docs) {
        return new KbSource() {
            @Override public String name() { return "test"; }
            @Override public List<Document> load() { return docs; }
        };
    }

    static Document doc(String id, String version, String text, Set<String> groups) {
        return new Document(id, id, text, groups, version);
    }

    @Test
    void neverReturnsWhatTheCallerMayNotSeeInAnyMode() throws Exception {
        KbIndex kb = newIndex("acl");
        kb.ingest(source(List.of(doc("public.md", "1", "Refunds are issued within 14 days of the return.", Set.of()),
                doc("secret.md", "1", "Refunds for fraud cases need risk review before payout.", Set.of("risk-team")))));
        for (KbIndex.Mode mode : KbIndex.Mode.values()) {
            assertThat(kb.search("refunds fraud review", 10, mode, Set.of())).extracting(r -> r.chunk().docId()).doesNotContain("secret.md");
        }
        assertThat(kb.search("refunds fraud review", 10, KbIndex.Mode.HYBRID, Set.of("risk-team")))
                .extracting(r -> r.chunk().docId()).contains("secret.md");
    }

    @Test
    void skipsUnchangedDocumentsAndRanksRelevantFirst() throws Exception {
        KbIndex kb = newIndex("versions");
        var docs = List.of(doc("a.md", "v1", "Shipping takes three to five business days.", Set.of()),
                doc("b.md", "v1", "Our refund policy allows returns within 30 days.", Set.of()));
        assertThat(kb.ingest(source(docs))).isEqualTo(2);
        int size = kb.size();
        assertThat(kb.ingest(source(docs))).isZero();
        assertThat(kb.size()).isEqualTo(size);
        assertThat(kb.search("refund policy returns", 1, KbIndex.Mode.BM25, Set.of())).singleElement()
                .extracting(r -> r.chunk().docId()).isEqualTo("b.md");
        assertThat(kb.name()).isEqualTo("versions");
    }
}
