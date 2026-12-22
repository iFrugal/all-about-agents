-- Approval inbox: risky tool calls wait here for a person (OWASP ASI09). Arguments are stored with secrets removed.
create table approvals (
    id            varchar(64)  primary key,
    tenant_id     varchar(64)  not null,
    run_id        varchar(64),
    agent         varchar(200),
    tool          varchar(200) not null,
    arguments     text,
    side_effect   varchar(32)  not null,
    reason        text,
    status        varchar(16)  not null,
    requested_by  varchar(200),
    requested_at  timestamp    not null,
    expires_at    timestamp    not null,
    decided_by    varchar(200),
    decided_at    timestamp,
    note          text
);
create index approvals_tenant_status on approvals (tenant_id, status, requested_at);
create index approvals_run on approvals (run_id);
