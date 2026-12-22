-- Remote MCP servers used as tool sources, with the approved tool list as JSON.
create table mcp_servers (
    tenant_id   varchar(64)  not null,
    name        varchar(100) not null,
    definition  text         not null,
    updated_by  varchar(200) not null,
    updated_at  timestamp    default current_timestamp,
    primary key (tenant_id, name)
);
