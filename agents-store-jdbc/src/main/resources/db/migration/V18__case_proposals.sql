-- Suggested dataset cases waiting for a person to approve or reject them.
create table case_proposals (
    tenant_id   varchar(64)  not null,
    id          varchar(64)  not null,
    dataset     varchar(500) not null,
    case_json   text         not null,
    status      varchar(16)  not null,
    source      varchar(200),
    guidance    text,
    actor       varchar(200) not null,
    created_at  timestamp    not null,
    decided_by  varchar(200),
    decided_at  timestamp,
    note        text,
    primary key (tenant_id, id)
);
create index case_proposals_list on case_proposals (tenant_id, created_at);
