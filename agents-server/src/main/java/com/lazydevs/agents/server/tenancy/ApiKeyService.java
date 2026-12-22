package com.lazydevs.agents.server.tenancy;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.eval.json.Json;

/**
 * Scoped API keys. Only a SHA-256 hash is stored; the plaintext is shown once at creation. Keys carry a
 * tenant and a role, can be revoked, and record when they were last used.
 */
@Service
public class ApiKeyService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final PlatformAudit audit;

    public ApiKeyService(JdbcClient jdbc, PlatformAudit audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public record Created(String id, String key) {}

    public Created create(String tenant, String name, Role role, String actor) {
        if (!tenant.matches("[a-z0-9][a-z0-9_-]{0,62}")) {
            throw new IllegalArgumentException("tenant id must be lowercase letters, digits, '-' or '_'");
        }
        byte[] b = new byte[24];
        RANDOM.nextBytes(b);
        String key = "aag_" + HexFormat.of().formatHex(b);
        String id = "key_" + HexFormat.of().formatHex(b, 0, 6);
        jdbc.sql("insert into api_keys (id, tenant_id, name, role, key_hash, prefix) values (?, ?, ?, ?, ?, ?)")
                .params(id, tenant, name, role.name(), Json.sha256(key), key.substring(0, 10)).update();
        audit.record(tenant, actor, "api_key.create", id, Json.object().put("name", name).put("role", role.name()));
        return new Created(id, key);
    }

    public Optional<Principal> authenticate(String key) {
        if (key == null || !key.startsWith("aag_") || key.length() > 100) {
            return Optional.empty();
        }
        var row = jdbc.sql("select id, tenant_id, role, name from api_keys where key_hash = ? and revoked_at is null")
                .param(Json.sha256(key))
                .query((rs, i) -> new Principal(rs.getString(2), Role.valueOf(rs.getString(3)), rs.getString(1), rs.getString(4)))
                .optional();
        row.ifPresent(p -> jdbc.sql("update api_keys set last_used_at = ? where id = ?").params(Timestamp.from(Instant.now()), p.keyId()).update());
        return row;
    }

    public void revoke(String tenant, String id, String actor) {
        int n = jdbc.sql("update api_keys set revoked_at = ? where tenant_id = ? and id = ? and revoked_at is null")
                .params(Timestamp.from(Instant.now()), tenant, id).update();
        if (n == 0) {
            throw new IllegalArgumentException("no active key " + id);
        }
        audit.record(tenant, actor, "api_key.revoke", id, null);
    }

    /** A key as an admin sees it. The key itself is never stored, only its first characters. */
    public record KeyRow(String id, String name, Role role, String prefix, Timestamp createdAt, Timestamp revokedAt, Timestamp lastUsedAt) {}

    public List<KeyRow> list(String tenant) {
        return jdbc.sql("select id, name, role, prefix, created_at, revoked_at, last_used_at from api_keys where tenant_id = ? order by created_at")
                .param(tenant).query(KeyRow.class).list();
    }
}
