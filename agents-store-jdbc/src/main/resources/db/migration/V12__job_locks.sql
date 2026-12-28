-- Locks shared by every server on this database, so a scheduled job runs on one server at a time.
create table job_locks (
    name          varchar(300) primary key,
    locked_until  timestamp    not null,
    locked_by     varchar(200) not null,
    locked_at     timestamp    not null
);
