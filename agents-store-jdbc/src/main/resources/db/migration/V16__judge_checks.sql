-- Scheduled judge drift checks: a judge scores its human-labeled items again on a cron schedule.
create table judge_checks (
    tenant_id    varchar(64)  not null,
    name         varchar(200) not null,
    config_path  varchar(500) not null,
    scorer       varchar(200) not null,
    cron         varchar(100) not null,
    webhook_url  varchar(1000),
    max_drop     double precision not null,
    enabled      boolean      not null,
    created_at   timestamp    default current_timestamp,
    last_run_at  timestamp,
    last_kappa   double precision,
    last_error   varchar(1000),
    primary key (tenant_id, name)
);
