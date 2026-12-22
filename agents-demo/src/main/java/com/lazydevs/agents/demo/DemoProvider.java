package com.lazydevs.agents.demo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.lazydevs.agents.eval.json.Json;

/**
 * Plays the model provider. The agent always asks for the deployment alias "nova-latest"; which model the
 * provider serves behind that alias lives in a small state file, so a "silent swap" changes nothing on the
 * team's side: same agent version, same config, same alias.
 */
public final class DemoProvider {

    public static final String ALIAS = "nova-latest";
    public static final String DEFAULT_MODEL = "nova-2026-06";

    private final Path stateFile;

    public DemoProvider(Path stateFile) {
        this.stateFile = stateFile;
    }

    public static DemoProvider atDefaultLocation() {
        String override = System.getenv("AGENTS_DEMO_PROVIDER_FILE");
        Path p = override != null ? Path.of(override) : Path.of(System.getProperty("user.home"), ".all-about-agents", "demo-provider.json");
        return new DemoProvider(p);
    }

    public String servedModel() {
        try {
            if (!Files.exists(stateFile)) {
                return DEFAULT_MODEL;
            }
            return Json.parse(Files.readString(stateFile)).path("serves").asString(DEFAULT_MODEL);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void serve(String model) {
        ModelProfile.byName(model);
        try {
            Files.createDirectories(stateFile.getParent());
            Files.writeString(stateFile, Json.pretty(Json.object().put("alias", ALIAS).put("serves", model)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Path stateFile() {
        return stateFile;
    }
}
