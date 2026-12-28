package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.model.Usage;

/** What every {@link TraceStore} must do, above all: never store a secret, and never cross tenants. */
public abstract class TraceStoreContract {

    /** A fresh, empty store that redacts personal data (the default setting). */
    protected abstract TraceStore newStore();

    static Trace trace(String caseId, String output) {
        Instant now = Instant.now();
        return new Trace(Trace.SCHEMA_VERSION, caseId, 1, "agent@1", Trace.OK, null, Json.text(output), List.of(), null,
                ModelInfo.UNKNOWN, Usage.ZERO, now, now, List.of(), List.of());
    }

    @Test
    void removesSecretsAndPersonalDataButKeepsIdentity() {
        TraceStore s = newStore();
        String id = s.save("t1", "otel", "req-1", trace("case-7", "key sk-ant-api03-abcdefghijklmnopqrstuvwxyz0123456789 mail jane.doe@example.com"), null);
        Trace stored = s.find("t1", id).orElseThrow();
        assertThat(stored.output().asString()).doesNotContain("sk-ant-api03-abcdefghijklmnopqrstuvwxyz0123456789").doesNotContain("jane.doe@example.com");
        assertThat(stored.caseId()).isEqualTo("case-7");
        assertThat(stored.targetVersion()).isEqualTo("agent@1");
    }

    @Test
    void neverCrossesTenants() {
        TraceStore s = newStore();
        String id = s.save("t1", "otel", "req-2", trace("c", "hello"), null);
        assertThat(s.find("t2", id)).isEmpty();
        assertThat(s.findAny("t2", "req-2")).isEmpty();
        assertThat(s.latest("t2", "otel", "c")).isEmpty();
        assertThat(s.list("t2", null, 10)).isEmpty();
        assertThat(s.recent("t2", "otel", 10)).isEmpty();
    }

    @Test
    void findsByIdOrExternalIdAndLatestByCase() {
        TraceStore s = newStore();
        String first = s.save("t1", "otel", "req-3", trace("c", "first"), null);
        String second = s.save("t1", "otel", "req-4", trace("c", "second"), null);
        assertThat(s.findAny("t1", first)).get().extracting(t -> t.output().asString()).isEqualTo("first");
        assertThat(s.findAny("t1", "req-4")).get().extracting(t -> t.output().asString()).isEqualTo("second");
        assertThat(s.latest("t1", "otel", "c")).get().extracting(t -> t.output().asString()).isEqualTo("second");
        assertThat(s.list("t1", "otel", 10)).extracting(TraceStore.Row::id).contains(first, second);
        assertThat(s.list("t1", "elsewhere", 10)).isEmpty();
    }

    @Test
    void tellsEvalTracesFromRealUse() {
        TraceStore s = newStore();
        String real = s.save("t1", "agent-a", "r", trace("c", "real"), null);
        String eval = s.save("t1", "agent-a", "e", trace("c", "eval"), null, true);
        assertThat(s.list("t1", null, null, 10)).extracting(TraceStore.Row::id).containsExactlyInAnyOrder(real, eval);
        assertThat(s.list("t1", null, false, 10)).extracting(TraceStore.Row::id).containsExactly(real);
        assertThat(s.list("t1", "agent-a", true, 10)).singleElement().satisfies(r -> {
            assertThat(r.id()).isEqualTo(eval);
            assertThat(r.inEval()).isTrue();
        });
        assertThat(s.list("t1", "agent-a", true, 0)).isEmpty();
        assertThat(s.list("t2", null, true, 10)).isEmpty();
        assertThat(s.latest("t1", "agent-a", "c")).as("both can be scored and promoted").isPresent();
    }

    @Test
    void purgesOnlyOlderTraces() {
        TraceStore s = newStore();
        s.save("t1", "otel", "x", trace("c", "old"), null);
        assertThat(s.purgeBefore("t1", Instant.now().minusSeconds(3600))).isZero();
        assertThat(s.purgeBefore("t1", Instant.now().plusSeconds(3600))).isEqualTo(1);
        assertThat(s.list("t1", null, 10)).isEmpty();
    }
}
