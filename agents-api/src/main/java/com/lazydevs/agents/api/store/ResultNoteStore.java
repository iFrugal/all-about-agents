package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;

/**
 * People's notes on eval results: a comment, an outcome override, or both, on one case trial of an eval run. The
 * stored results never change; an override is a separate, attributed layer, and the newest one for a case wins.
 */
public interface ResultNoteStore {

    /** {@code outcome} is pass or fail when the note overrides the case, else null. */
    record Note(long seq, String experimentId, String caseId, int trial, String outcome, String comment, String actor, Timestamp createdAt) {}

    Note add(String tenant, Note note);

    /** Oldest first. */
    List<Note> list(String tenant, String experimentId);
}
