package com.lazydevs.agents.server.api;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.lazydevs.agents.server.secrets.SecretVault;
import com.lazydevs.agents.server.tenancy.Principal;
import com.lazydevs.agents.server.tenancy.Role;

import io.swagger.v3.oas.annotations.Operation;

/** Write-only secrets: set, list names, delete. No endpoint returns a value. */
@RestController
@RequestMapping("/api/v1")
public class SecretController {

    private final SecretVault vault;

    public SecretController(SecretVault vault) {
        this.vault = vault;
    }

    /** {@code readable} is false when the secret was saved with another key than this server's. */
    public record SecretRow(String name, String reference, boolean readable, String updatedBy, String updatedAt) {}

    /** {@code enabled} is false until the server has a secrets key. */
    public record Secrets(boolean enabled, List<SecretRow> secrets) {}

    public record SecretValue(String value) {}

    @Operation(summary = "List secret names (never values)")
    @GetMapping("/secrets")
    public Secrets list(HttpServletRequest req) {
        String tenant = Principal.of(req).require(Role.EDITOR).tenant();
        return new Secrets(vault.enabled(), vault.list(tenant).stream()
                .map(s -> new SecretRow(s.name(), SecretVault.PREFIX + s.name(), vault.readable(s), s.updatedBy(),
                        s.updatedAt() == null ? null : s.updatedAt().toInstant().toString()))
                .toList());
    }

    @Operation(summary = "Set a secret. The value is encrypted and can never be read back")
    @PutMapping("/secrets/{name}")
    public ResponseEntity<Void> put(HttpServletRequest req, @PathVariable String name, @RequestBody SecretValue body) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        vault.put(p.tenant(), p.actor(), name, body.value());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Delete a secret. Tools that use it fail until it is set again")
    @DeleteMapping("/secrets/{name}")
    public ResponseEntity<Void> delete(HttpServletRequest req, @PathVariable String name) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        return vault.delete(p.tenant(), p.actor(), name) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> off(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", String.valueOf(e.getMessage())));
    }
}
