package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.ReviewStore;
import com.lazydevs.agents.api.store.ReviewStore.Item;
import com.lazydevs.agents.api.store.ReviewStore.Status;

/** What every {@link ReviewStore} must do: queue each verdict once, keep one label per reviewer, stay in the tenant. */
public abstract class ReviewStoreContract {

    protected abstract ReviewStore newStore();

    static Item item(String id, String caseId) {
        return new Item(id, "exp1", caseId, 1, "helpful", "judge-a", false, 0.4, "too vague", Status.OPEN);
    }

    @Test
    void queuesOncePerVerdict() {
        ReviewStore s = newStore();
        assertThat(s.enqueue("t1", item("r1", "c1"))).isTrue();
        assertThat(s.enqueue("t1", item("r2", "c1"))).as("same case, trial and scorer").isFalse();
        assertThat(s.enqueue("t1", item("r3", "c2"))).isTrue();
        assertThat(s.list("t1", null, 10)).extracting(Item::id).containsExactly("r1", "r3");
        Item r1 = s.find("t1", "r1").orElseThrow();
        assertThat(r1.judgeValue()).isEqualTo(0.4);
        assertThat(r1.status()).isEqualTo(Status.OPEN);
        assertThat(s.find("t2", "r1")).isEmpty();
        assertThat(s.list("t2", null, 10)).isEmpty();
    }

    @Test
    void labelsReplaceAndMarkLabeled() {
        ReviewStore s = newStore();
        s.enqueue("t1", item("r1", "c1"));
        s.enqueue("t1", item("r2", "c2"));
        assertThat(s.label("t2", "r1", "l0", "mallory", true, null)).isFalse();
        assertThat(s.label("t1", "missing", "l0", "alice", true, null)).isFalse();
        assertThat(s.label("t1", "r1", "l1", "alice", true, "fine")).isTrue();
        assertThat(s.label("t1", "r1", "l2", "alice", false, "changed my mind")).isTrue();
        assertThat(s.label("t1", "r1", "l3", "bob", false, null)).isTrue();
        assertThat(s.labels("t1", "r1")).extracting(ReviewStore.Label::actor).containsExactlyInAnyOrder("alice", "bob");
        assertThat(s.labels("t1", "r1")).allMatch(l -> !l.humanPass());
        assertThat(s.find("t1", "r1").orElseThrow().status()).isEqualTo(Status.LABELED);
        assertThat(s.list("t1", Status.OPEN, 10)).extracting(Item::id).containsExactly("r2");
        assertThat(s.labelsForJudge("t1", "judge-a")).containsExactlyInAnyOrder(Map.entry("r1", false), Map.entry("r1", false));
        assertThat(s.labelsForJudge("t1", "judge-b")).isEmpty();
    }

    @Test
    void keepsCalibrationsNewestFirst() throws Exception {
        ReviewStore s = newStore();
        s.saveCalibration("t1", "c1", new ReviewStore.Calibration("judge-a", 40, 0.8, 0.6, true, "binary", "{}", null));
        Thread.sleep(20);
        s.saveCalibration("t1", "c2", new ReviewStore.Calibration("judge-a", 50, 0.7, 0.4, false, "binary", "{}", null));
        s.saveCalibration("t1", "c3", new ReviewStore.Calibration("judge-b", 10, 0.9, 0.8, true, "binary", "{}", null));
        assertThat(s.latestCalibration("t1", "judge-a").orElseThrow().n()).isEqualTo(50);
        assertThat(s.latestCalibration("t2", "judge-a")).isEmpty();
        assertThat(s.calibrations("t1", 10)).hasSize(3);
        assertThat(s.calibrations("t1", 10).getFirst().createdAt()).isNotNull();
    }
}
