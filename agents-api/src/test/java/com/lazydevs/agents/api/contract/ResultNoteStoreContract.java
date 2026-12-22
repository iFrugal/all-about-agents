package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.ResultNoteStore;
import com.lazydevs.agents.api.store.ResultNoteStore.Note;

/** What every {@link ResultNoteStore} must do: keep notes per eval run in order, never mixing tenants. */
public abstract class ResultNoteStoreContract {

    protected abstract ResultNoteStore newStore();

    @Test
    void keepsNotesInOrder() {
        ResultNoteStore s = newStore();
        Note a = s.add("t1", new Note(0, "exp_1", "c1", 0, null, "Judge missed the tone.", "alice", null));
        s.add("t1", new Note(0, "exp_1", "c1", 0, "pass", "Reference answer was wrong.", "bob", null));
        s.add("t1", new Note(0, "exp_2", "c1", 0, "fail", "x", "bob", null));
        assertThat(a.seq()).isPositive();
        assertThat(a.createdAt()).isNotNull();
        var notes = s.list("t1", "exp_1");
        assertThat(notes).extracting(Note::actor).containsExactly("alice", "bob");
        assertThat(notes.get(0).outcome()).isNull();
        assertThat(notes.get(1).outcome()).isEqualTo("pass");
        assertThat(s.list("t2", "exp_1")).isEmpty();
    }
}
