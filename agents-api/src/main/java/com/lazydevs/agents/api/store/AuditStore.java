package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;

import com.lazydevs.agents.eval.json.Json;

/**
 * The append-only, hash-chained audit log. Each entry's hash covers the previous entry's hash, so deleting or
 * editing a row breaks the chain. An implementation appends atomically: two appends for one tenant never share a
 * previous hash.
 */
public interface AuditStore {

    String GENESIS = "0".repeat(64);

    record Entry(long seq, String actor, String action, String target, String detailJson, String prevHash, String hash, Timestamp createdAt) {}

    /** The hash an entry must have, given the previous entry's hash. */
    static String hash(String prevHash, String tenant, String actor, String action, String target, String detailJson) {
        return Json.sha256(prevHash + "|" + tenant + "|" + actor + "|" + action + "|" + target + "|" + detailJson);
    }

    /** Appends an entry, chaining it to the tenant's latest one. */
    void append(String tenant, String actor, String action, String target, String detailJson);

    /** Newest first. */
    List<Entry> recent(String tenant, int limit);

    /** The whole chain, oldest first, for verification. */
    List<Entry> chain(String tenant);
}
