package com.lazydevs.agents.server.api;

import java.io.IOException;
import java.util.Map;
import java.util.NoSuchElementException;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.server.service.SuiteFiles;
import com.lazydevs.agents.server.tenancy.Principal;
import com.lazydevs.agents.server.tenancy.Role;
import io.swagger.v3.oas.annotations.Operation;

/**
 * Read and edit eval suites (YAML files in the workspace). Saving needs the admin role: the workspace is shared by
 * every tenant, so a change to a suite changes it for all of them.
 */
@RestController
@RequestMapping("/api/v1")
public class SuiteController {

    private final SuiteFiles suites;

    public SuiteController(SuiteFiles suites) {
        this.suites = suites;
    }

    /** {@code baseHash} is the hash the file was read with, or null to create a new suite. */
    public record SuiteSave(String path, String yaml, String baseHash) {}

    @Operation(summary = "Read an eval suite's YAML, with the hash to send back when saving")
    @GetMapping("/suites/source")
    public SuiteFiles.Source read(HttpServletRequest req, @RequestParam String path) throws IOException {
        Principal.of(req).require(Role.VIEWER);
        return suites.read(path);
    }

    @Operation(summary = "Create or change an eval suite; refused if the file changed since it was read")
    @PutMapping("/suites")
    public SuiteFiles.Source save(HttpServletRequest req, @RequestBody SuiteSave body) throws IOException {
        Principal p = Principal.of(req).require(Role.ADMIN);
        return suites.save(p.tenant(), p.actor(), body.path(), body.yaml(), body.baseHash());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return error(HttpStatus.BAD_REQUEST, e);
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> missing(NoSuchElementException e) {
        return error(HttpStatus.NOT_FOUND, e);
    }

    @ExceptionHandler(SuiteFiles.Conflict.class)
    public ResponseEntity<Map<String, String>> conflict(SuiteFiles.Conflict e) {
        return error(HttpStatus.CONFLICT, e);
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, RuntimeException e) {
        return ResponseEntity.status(status).body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }
}
