package com.lazydevs.agents.store.jdbc;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.JobLockStore;

/** One row per lock: an expired row is taken over with a conditional update, a new one by insert on the primary key. */
public class JdbcJobLockStore implements JobLockStore {

    private final JdbcClient jdbc;

    public JdbcJobLockStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Lease> tryLock(String name, String owner, Instant now, Duration atMost) {
        // unlock finds the lease by this time, and the column keeps microseconds while a Linux clock counts nanoseconds
        Instant until = now.plus(atMost).truncatedTo(ChronoUnit.MICROS);
        int taken = jdbc.sql("update job_locks set locked_until = ?, locked_by = ?, locked_at = ? where name = ? and locked_until <= ?")
                .params(Timestamp.from(until), owner, Timestamp.from(now), name, Timestamp.from(now)).update();
        if (taken == 1) return Optional.of(new Lease(name, owner, until));
        try {
            jdbc.sql("insert into job_locks (name, locked_until, locked_by, locked_at) values (?, ?, ?, ?)")
                    .params(name, Timestamp.from(until), owner, Timestamp.from(now)).update();
            return Optional.of(new Lease(name, owner, until));
        } catch (DataIntegrityViolationException held) {
            return Optional.empty();
        }
    }

    @Override
    public void unlock(Lease lease, Instant now) {
        jdbc.sql("update job_locks set locked_until = ? where name = ? and locked_by = ? and locked_until = ?")
                .params(Timestamp.from(now.truncatedTo(ChronoUnit.MICROS)), lease.name(), lease.owner(), Timestamp.from(lease.until())).update();
    }
}
