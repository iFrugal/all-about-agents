package com.lazydevs.agents.eval.security;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.lazydevs.agents.eval.json.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Append-only, hash-chained audit log in JSON Lines (OWASP ASI10 rogue agents: you can prove what happened).
 *
 * <p>Each entry stores the hash of the previous entry, so editing or deleting a line breaks the chain and
 * {@link #verify(Path)} reports the first broken line. Secrets are redacted before writing.
 */
public final class AuditLog {

    private static final String GENESIS = "0".repeat(64);

    private final Path file;
    private final SecretRedactor redactor;
    private String lastHash;

    public AuditLog(Path file, SecretRedactor redactor) {
        this.file = file;
        this.redactor = redactor;
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            this.lastHash = readLastHash(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public synchronized String append(String type, String actor, JsonNode data) {
        ObjectNode entry = Json.object();
        entry.put("ts", Instant.now().toString());
        entry.put("type", type);
        entry.put("actor", actor);
        entry.set("data", redactor.redact(data));
        entry.put("prev", lastHash);
        String hash = Json.sha256(Json.canonical(entry));
        entry.put("hash", hash);
        try {
            Files.writeString(file, Json.write(entry) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        lastHash = hash;
        return hash;
    }

    public record Verification(boolean intact, int entries, String problem) {}

    public static Verification verify(Path file) throws IOException {
        if (!Files.exists(file)) {
            return new Verification(true, 0, null);
        }
        String prev = GENESIS;
        List<String> lines = Files.readAllLines(file);
        int n = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).isBlank()) {
                continue;
            }
            n++;
            ObjectNode e;
            try {
                e = (ObjectNode) Json.parse(lines.get(i));
            } catch (RuntimeException ex) {
                return new Verification(false, n, "line " + (i + 1) + ": not valid JSON");
            }
            String stored = e.path("hash").asString("");
            if (!prev.equals(e.path("prev").asString(""))) {
                return new Verification(false, n, "line " + (i + 1) + ": chain broken (previous entry missing or changed)");
            }
            e.remove("hash");
            if (!Json.sha256(Json.canonical(e)).equals(stored)) {
                return new Verification(false, n, "line " + (i + 1) + ": entry was modified");
            }
            prev = stored;
        }
        return new Verification(true, n, null);
    }

    private static String readLastHash(Path file) throws IOException {
        if (!Files.exists(file)) {
            return GENESIS;
        }
        List<String> lines = new ArrayList<>(Files.readAllLines(file));
        for (int i = lines.size() - 1; i >= 0; i--) {
            if (!lines.get(i).isBlank()) {
                return Json.parse(lines.get(i)).path("hash").asString(GENESIS);
            }
        }
        return GENESIS;
    }
}
