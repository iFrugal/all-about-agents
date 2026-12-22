-- Eval runs in progress and a checkpoint of each finished case trial, so an interrupted run can resume.
create table eval_runs (
    id             varchar(64)  primary key,
    tenant_id      varchar(64)  not null,
    config_path    varchar(500) not null,
    config_hash    varchar(100) not null,
    dataset_hash   varchar(100) not null,
    status         varchar(16)  not null,
    done           int          not null,
    total          int          not null,
    experiment_id  varchar(64),
    pass_rate      double precision,
    error          varchar(1000),
    actor          varchar(200) not null,
    owner          varchar(100) not null,
    started_at     timestamp    not null,
    heartbeat_at   timestamp    not null
);
create index eval_runs_tenant on eval_runs (tenant_id, started_at);
create table eval_run_cases (
    run_id     varchar(64)  not null,
    tenant_id  varchar(64)  not null,
    case_id    varchar(200) not null,
    trial      int          not null,
    result     text         not null,
    primary key (run_id, case_id, trial)
);
