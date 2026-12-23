-- Embedding vectors already computed, keyed by embedder and a SHA-256 of the text (the text is not stored).
create table kb_embeddings (
    embedder    varchar(200) not null,
    text_hash   char(64)     not null,
    dims        int          not null,
    vector      text         not null,
    created_at  timestamp    default current_timestamp,
    primary key (embedder, text_hash)
);
