package com.lazydevs.agents.server.tenancy;

import com.lazydevs.agents.api.store.ApiKeyStore;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.lazydevs.agents.eval.json.Json;

/**
 * Scoped API keys. Only a SHA-256 hash is stored; the plaintext is shown once at creation. Keys carry a
 * tenant and a role, can be revoked, and record when they were last used.
 */
@Service
public class ApiKeyService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final ApiKeyStore keys;
    private final PlatformAudit audit;

    public ApiKeyService(ApiKeyStore keys, PlatformAudit audit) {
        this.keys = keys;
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
        keys.create(id, tenant, name, role.name(), Json.sha256(key), key.substring(0, 10));
        audit.record(tenant, actor, "api_key.create", id, Json.object().put("name", name).put("role", role.name()));
        return new Created(id, key);
    }

    public Optional<Principal> authenticate(String key) {
        if (key == null || !key.startsWith("aag_") || key.length() > 100) {
            return Optional.empty();
        }
        var row = keys.findActive(Json.sha256(key)).map(k -> new Principal(k.tenant(), Role.valueOf(k.role()), k.id(), k.name()));
        row.ifPresent(p -> keys.touch(p.keyId(), Instant.now()));
        return row;
    }

    public void revoke(String tenant, String id, String actor) {
        if (!keys.revoke(tenant, id, Instant.now())) {
            throw new IllegalArgumentException("no active key " + id);
        }
        audit.record(tenant, actor, "api_key.revoke", id, null);
    }

    /** A key as an admin sees it. The key itself is never stored, only its first characters. */
    public record KeyRow(String id, String name, Role role, String prefix, Timestamp createdAt, Timestamp revokedAt, Timestamp lastUsedAt) {}

    public List<KeyRow> list(String tenant) {
        return keys.list(tenant).stream()
                .map(k -> new KeyRow(k.id(), k.name(), Role.valueOf(k.role()), k.prefix(), k.createdAt(), k.revokedAt(), k.lastUsedAt())).toList();
    }
}
