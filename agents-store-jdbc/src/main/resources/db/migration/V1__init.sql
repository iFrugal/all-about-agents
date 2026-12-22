-- Phase 0 schema. tenant_id is on every row from day one so multi-tenancy needs no data migration later.
create table experiments (
    id             varchar(64)  primary key,
    tenant_id      varchar(64)  not null default 'default',
    name           varchar(200) not null,
    started_at     timestamp,
    finished_at    timestamp,
    pass_rate      double precision,
    passed         boolean,
    agent_version  varchar(200),
    config_hash    varchar(64),
    dataset_hash   varchar(64),
    result_json    text         not null,
    created_at     timestamp    default current_timestamp
);
create index experiments_tenant_name on experiments (tenant_id, name, started_at);

create table case_results (
    experiment_id  varchar(64)  not null references experiments (id) on delete cascade,
    tenant_id      varchar(64)  not null default 'default',
    case_id        varchar(200) not null,
    trial          int          not null,
    outcome        varchar(16)  not null,
    weighted_score double precision,
    primary key (experiment_id, case_id, trial)
);

create table baselines (
    tenant_id      varchar(64)  not null default 'default',
    name           varchar(200) not null,
    experiment_id  varchar(64)  not null references experiments (id),
    set_at         timestamp    default current_timestamp,
    primary key (tenant_id, name)
);

create table judge_cache (
    cache_key      varchar(64)  primary key,
    response_json  text         not null,
    created_at     timestamp    default current_timestamp
);
