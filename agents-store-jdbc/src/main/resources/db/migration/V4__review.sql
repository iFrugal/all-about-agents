-- Phase 2: human review queue, labels and judge calibrations.
create table review_items (
    id             varchar(64)  primary key,
    tenant_id      varchar(64)  not null default 'default',
    experiment_id  varchar(64)  not null,
    case_id        varchar(200) not null,
    trial          int          not null,
    scorer         varchar(200) not null,
    judge_key      varchar(400) not null,
    judge_pass     boolean      not null,
    judge_value    double precision,
    reason         varchar(32)  not null,
    status         varchar(16)  not null default 'open',
    created_at     timestamp    default current_timestamp,
    unique (tenant_id, experiment_id, case_id, trial, scorer)
);
create index review_items_open on review_items (tenant_id, status, created_at);

create table labels (
    id             varchar(64)  primary key,
    tenant_id      varchar(64)  not null default 'default',
    item_id        varchar(64)  not null references review_items (id),
    actor          varchar(200) not null,
    human_pass     boolean      not null,
    comment        varchar(4000),
    created_at     timestamp    default current_timestamp,
    unique (tenant_id, item_id, actor)
);

create table calibrations (
    id             varchar(64)  primary key,
    tenant_id      varchar(64)  not null default 'default',
    judge_key      varchar(400) not null,
    n              int          not null,
    accuracy       double precision not null,
    kappa          double precision not null,
    can_gate       boolean      not null,
    kind           varchar(16)  not null,
    detail_json    text,
    created_at     timestamp    default current_timestamp
);
create index calibrations_key on calibrations (tenant_id, judge_key, created_at);
