-- Phase 3: usage metering per tenant per day.
create table usage_daily (
    tenant_id      varchar(64)  not null,
    usage_day      date         not null,
    runs           int          not null default 0,
    case_runs      int          not null default 0,
    input_tokens   bigint       not null default 0,
    output_tokens  bigint       not null default 0,
    cost_usd       double precision not null default 0,
    primary key (tenant_id, usage_day)
);
