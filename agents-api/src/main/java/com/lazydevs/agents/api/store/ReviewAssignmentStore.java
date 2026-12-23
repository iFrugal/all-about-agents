package com.lazydevs.agents.api.store;

import java.util.List;
import java.util.Map;

/** Which reviewers are asked to label which review items. An item can be given to several reviewers, to measure how far they agree. */
public interface ReviewAssignmentStore {

    /** Adds the assignment unless it exists. Returns true when it was added. */
    boolean assign(String tenant, String itemId, String reviewer, String assignedBy);

    /** Item ids given to the reviewer, oldest assignment first. */
    List<String> forReviewer(String tenant, String reviewer, int limit);

    /** Reviewers of each of the given items. Items without any are left out. */
    Map<String, List<String>> forItems(String tenant, List<String> itemIds);

    /** How many items each reviewer has been given. */
    Map<String, Integer> load(String tenant);
}
