-- Encrypted secrets (AES-GCM, key outside the database). Values are never stored in clear.
create table secrets (
    tenant_id   varchar(64)   not null,
    name        varchar(100)  not null,
    ciphertext  varchar(20000) not null,
    key_id      varchar(64)   not null,
    updated_by  varchar(200)  not null,
    updated_at  timestamp     default current_timestamp,
    primary key (tenant_id, name)
);
