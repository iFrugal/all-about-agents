-- Two appends to one tenant's audit chain can never share a previous hash, even from two servers: the second
-- insert fails and the store retries on the new head of the chain.
create unique index platform_audit_chain on platform_audit (tenant_id, prev_hash);
