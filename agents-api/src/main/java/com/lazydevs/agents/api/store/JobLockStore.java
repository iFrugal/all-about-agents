package com.lazydevs.agents.api.store;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Named locks shared by every server on one database, so a scheduled job runs on one server at a time. A lock is
 * held until it is released or {@code atMost} passes, whichever comes first, so a server that dies mid-job cannot
 * hold it forever. Times come from the caller's clock.
 *
 * <p>Kept behind an interface so a scheduler library (for example one built on ShedLock) can replace it.
 */
public interface JobLockStore {

    /** A lock this server holds. */
    record Lease(String name, String owner, Instant until) {}

    /** Takes the lock if nobody holds it, or the holder's time is up. Empty when another server holds it. */
    Optional<Lease> tryLock(String name, String owner, Instant now, Duration atMost);

    /** Releases the lock if this lease still holds it. */
    void unlock(Lease lease, Instant now);
}
