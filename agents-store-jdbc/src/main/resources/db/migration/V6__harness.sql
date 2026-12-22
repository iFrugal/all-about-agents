-- Harness: agent definitions (versioned, immutable once saved), knowledge bases, agent runs.
create table agents (
    tenant_id      varchar(64)  not null,
    name           varchar(100) not null,
    version        varchar(64)  not null,
    kind           varchar(16)  not null,
    spec_json      text         not null,
    created_by     varchar(200),
    created_at     timestamp    default current_timestamp,
    primary key (tenant_id, name, version)
);

create table knowledge_bases (
    tenant_id      varchar(64)  not null,
    name           varchar(100) not null,
    folder         varchar(1000) not null,
    access_json    text,
    created_at     timestamp    default current_timestamp,
    primary key (tenant_id, name)
);

create table agent_runs (
    id             varchar(64)  primary key,
    tenant_id      varchar(64)  not null,
    agent          varchar(200) not null,
    status         varchar(16)  not null,
    answer         text,
    trace_id       varchar(64),
    created_by     varchar(200),
    created_at     timestamp    default current_timestamp,
    finished_at    timestamp
);
create index agent_runs_tenant on agent_runs (tenant_id, created_at);
