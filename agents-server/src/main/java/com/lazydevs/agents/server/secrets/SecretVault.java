package com.lazydevs.agents.server.secrets;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import jakarta.annotation.PostConstruct;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.SecretStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.server.tenancy.PlatformAudit;

/**
 * Secrets for tool and MCP headers, kept encrypted (AES-256-GCM) with a key from {@code AGENTS_SECRETS_KEY}, never
 * from the database. A value is bound to its tenant and name, so ciphertext copied to another slot does not decrypt.
 * Values can be set and used, never read back. The redactor knows every value (of 8 characters or more), so none shows in
 * traces, logs or answers. References look like {@code secret://name}; anything else names an environment variable.
 */
@Service
public class SecretVault {

    public static final String PREFIX = "secret://";
    private static final String VERSION = "v1:";
    private static final Logger log = LoggerFactory.getLogger(SecretVault.class);
    private static final int IV_BYTES = 12;

    private final SecretStore store;
    private final PlatformAudit audit;
    private final SecretKeySpec key;
    private final String keyId;
    private final Function<String, String> env;
    private final SecureRandom random = new SecureRandom();
    /** The ciphertexts whose values the redactor knows already. */
    private volatile Set<String> learned = Set.of();

    @org.springframework.beans.factory.annotation.Autowired
    public SecretVault(SecretStore store, PlatformAudit audit, @Value("${agents.secrets.key:}") String keyBase64) {
        this(store, audit, keyBase64, System::getenv);
    }

    public SecretVault(SecretStore store, PlatformAudit audit, String keyBase64, Function<String, String> env) {
        this.store = store;
        this.audit = audit;
        this.env = env;
        if (keyBase64 == null || keyBase64.isBlank()) {
            this.key = null;
            this.keyId = null;
        } else {
            byte[] raw;
            try {
                raw = Base64.getDecoder().decode(keyBase64.strip());
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("AGENTS_SECRETS_KEY must be base64");
            }
            if (raw.length != 32) throw new IllegalStateException("AGENTS_SECRETS_KEY must be 32 random bytes, base64 encoded (openssl rand -base64 32)");
            this.key = new SecretKeySpec(raw, "AES");
            this.keyId = sha256(raw).substring(0, 12);
        }
    }

    public boolean enabled() {
        return key != null;
    }

    public void put(String tenant, String actor, String name, String value) {
        requireKey();
        if (name == null || !name.matches("[a-z][a-z0-9_-]{1,60}")) {
            throw new IllegalArgumentException("secret name must be lowercase letters, digits, '-' and '_'");
        }
        if (value == null || value.isEmpty()) throw new IllegalArgumentException("value is required");
        if (value.length() > 8000) throw new IllegalArgumentException("value is longer than 8000 characters");
        SecretRedactor.global().register(value);
        store.put(tenant, new SecretStore.Secret(name, encrypt(tenant, name, value), keyId, actor, null));
        audit.record(tenant, actor, "secret.put", name, Json.object().put("keyId", keyId));
    }

    /**
     * Makes the redactor know every stored value this server can read, whoever set it and whether or not a tool has used it
     * yet: a caller may paste one into a prompt. Runs at start and then again and again, for secrets set on other servers.
     */
    @PostConstruct
    @Scheduled(fixedDelayString = "${agents.secrets.refresh-ms:30000}", initialDelayString = "${agents.secrets.refresh-ms:30000}")
    public void learn() {
        if (key == null) return;
        Set<String> now = new HashSet<>();
        try {
            for (SecretStore.Owned o : store.all()) {
                SecretStore.Secret s = o.secret();
                if (!readable(s)) continue;
                now.add(s.ciphertext());
                if (learned.contains(s.ciphertext())) continue;
                try {
                    SecretRedactor.global().register(decrypt(o.tenant(), s.name(), s.ciphertext()));
                } catch (IllegalStateException e) {
                    log.warn("Cannot redact a secret of tenant {}: {}", o.tenant(), e.getMessage());
                }
            }
            learned = now;
        } catch (RuntimeException e) {
            log.warn("Could not read the stored secrets to redact them: {}", e.getMessage());
        }
    }

    public boolean delete(String tenant, String actor, String name) {
        boolean gone = store.delete(tenant, name);
        if (gone) audit.record(tenant, actor, "secret.delete", name, null);
        return gone;
    }

    /** Names and when they changed, never values. */
    public List<SecretStore.Secret> list(String tenant) {
        return store.list(tenant).stream().map(s -> new SecretStore.Secret(s.name(), null, s.keyId(), s.updatedBy(), s.updatedAt())).toList();
    }

    /** Whether the key of this server can read a secret, so a key change shows before a call fails. */
    public boolean readable(SecretStore.Secret s) {
        return keyId != null && keyId.equals(s.keyId());
    }

    /** Checks a reference when it is saved: a secret that exists, or an environment variable name. */
    public static void checkReference(String ref) {
        if (ref == null) throw new IllegalArgumentException("a header needs a secret or environment variable");
        if (ref.startsWith(PREFIX)) {
            if (!ref.substring(PREFIX.length()).matches("[a-z][a-z0-9_-]{1,60}")) throw new IllegalArgumentException("not a secret name: " + ref);
        } else if (!ref.matches("[A-Za-z_][A-Za-z0-9_]{0,100}")) {
            throw new IllegalArgumentException("not an environment variable name or secret://name: " + ref);
        }
    }

    /** The value a reference stands for, or null when it is not set. */
    public String resolve(String tenant, String ref) {
        String value;
        if (ref != null && ref.startsWith(PREFIX)) {
            String name = ref.substring(PREFIX.length());
            var s = store.find(tenant, name).orElse(null);
            if (s == null) return null;
            requireKey();
            if (!keyId.equals(s.keyId())) throw new IllegalStateException("secret " + name + " was saved with another key; set it again");
            value = decrypt(tenant, name, s.ciphertext());
        } else {
            value = ref == null ? null : env.apply(ref);
        }
        if (value != null && !value.isBlank()) SecretRedactor.global().register(value);
        return value;
    }

    public Function<String, String> resolver(String tenant) {
        return ref -> resolve(tenant, ref);
    }

    private void requireKey() {
        if (key == null) throw new IllegalStateException("secrets are off: set AGENTS_SECRETS_KEY (32 random bytes, base64) to use them");
    }

    private String encrypt(String tenant, String name, String value) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            c.updateAAD(aad(tenant, name));
            byte[] ct = c.doFinal(value.getBytes(StandardCharsets.UTF_8));
            return VERSION + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("could not encrypt the secret", e);
        }
    }

    private String decrypt(String tenant, String name, String stored) {
        if (stored == null || !stored.startsWith(VERSION)) throw new IllegalStateException("secret " + name + " is not in a known format");
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(VERSION.length()));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, all, 0, IV_BYTES));
            c.updateAAD(aad(tenant, name));
            return new String(c.doFinal(all, IV_BYTES, all.length - IV_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("secret " + name + " could not be decrypted (wrong key, or it was moved)");
        }
    }

    private static byte[] aad(String tenant, String name) {
        return (tenant + "\u0000" + name).getBytes(StandardCharsets.UTF_8);
    }

    private static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
