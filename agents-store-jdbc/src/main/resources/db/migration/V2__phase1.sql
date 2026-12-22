-- Phase 1: imported traces (OpenTelemetry), canary schedules and drift alerts.
create table traces (
    id             varchar(64)  primary key,
    tenant_id      varchar(64)  not null default 'default',
    source         varchar(64)  not null,
    external_id    varchar(200),
    case_id        varchar(200) not null,
    trial          int          not null default 1,
    trace_json     text         not null,
    raw_json       text,
    received_at    timestamp    default current_timestamp
);
create index traces_case on traces (tenant_id, source, case_id, received_at);

create table canary_schedules (
    tenant_id      varchar(64)  not null default 'default',
    name           varchar(200) not null,
    config_path    varchar(1000) not null,
    baseline       varchar(200) not null,
    cron           varchar(100) not null,
    webhook_url    varchar(1000),
    enabled        boolean      not null default true,
    last_run_at    timestamp,
    primary key (tenant_id, name)
);

create table alerts (
    id             varchar(64)  primary key,
    tenant_id      varchar(64)  not null default 'default',
    schedule_name  varchar(200),
    experiment_id  varchar(64),
    baseline_id    varchar(64),
    label          varchar(16),
    headline       varchar(1000),
    detail_json    text,
    created_at     timestamp    default current_timestamp
);
