package com.lazydevs.agents.eval.scoring.builtin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.scoring.Scorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import com.lazydevs.agents.eval.security.SecretRedactor;
import tools.jackson.databind.JsonNode;

/**
 * Custom scorer written in any language, run out of process (OWASP ASI05 unexpected code execution).
 *
 * <p>The scorer reads {case, trace, expectation, config} as JSON on stdin and prints {value, label, reason}.
 * Isolation: with {@code config.image} it runs in a container with no network, a read-only filesystem,
 * dropped capabilities, and memory, CPU and process limits. Without an image it refuses to run unless the
 * operator opted in with {@code AGENTS_ALLOW_UNSANDBOXED=1}; even then it gets an empty environment (no secrets),
 * a temporary working directory, a time limit and an output size limit.
 */
public final class CommandScorer implements Scorer {

    private static final int MAX_OUTPUT = 256 * 1024;

    @Override public String type() { return "command"; }
    @Override public String version() { return "command/1"; }
    @Override public boolean needsExpectation() { return false; }
    @Override public boolean expensive() { return true; }

    @Override
    public ScoreResult score(EvalCase c, Trace t, JsonNode expected, JsonNode config, ScorerContext ctx) {
        if (config == null || !config.has("command")) {
            return ScoreResult.error("command scorer needs config.command (a list of arguments)");
        }
        List<String> cmd = new ArrayList<>();
        config.get("command").forEach(n -> cmd.add(n.asString()));
        String image = Outputs.cfgText(config, "image", null);
        long timeoutMs = (long) Outputs.cfgNum(config, "timeoutMs", 10_000);
        List<String> full = new ArrayList<>();
        if (image != null) {
            full.addAll(List.of("docker", "run", "--rm", "-i", "--network", "none", "--read-only", "--cap-drop", "ALL",
                    "--security-opt", "no-new-privileges", "--pids-limit", "64", "--memory", "256m", "--cpus", "0.5",
                    "--tmpfs", "/tmp:rw,size=16m", image));
            full.addAll(cmd);
        } else if ("1".equals(System.getenv("AGENTS_ALLOW_UNSANDBOXED"))) {
            full.addAll(cmd);
        } else {
            return ScoreResult.error("refusing to run custom code without a sandbox: set config.image (container), "
                    + "or AGENTS_ALLOW_UNSANDBOXED=1 for trusted local code");
        }
        var payload = Json.object();
        payload.set("case", Json.tree(c));
        payload.set("trace", Json.tree(t));
        payload.set("expectation", expected);
        payload.set("config", config.path("scorerConfig"));
        Path dir = null;
        try {
            dir = Files.createTempDirectory("agents-scorer");
            ProcessBuilder pb = new ProcessBuilder(full).directory(dir.toFile()).redirectErrorStream(false);
            pb.environment().clear();
            pb.environment().put("PATH", "/usr/local/bin:/usr/bin:/bin");
            Process p = pb.start();
            try (OutputStream in = p.getOutputStream()) {
                in.write(Json.write(payload).getBytes(StandardCharsets.UTF_8));
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Thread reader = Thread.ofVirtual().start(() -> copyLimited(p.getInputStream(), out));
            Thread.ofVirtual().start(() -> copyLimited(p.getErrorStream(), new ByteArrayOutputStream()));
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                return ScoreResult.error("custom scorer exceeded " + timeoutMs + " ms");
            }
            reader.join(1000);
            if (p.exitValue() != 0) {
                return ScoreResult.error("custom scorer exited with " + p.exitValue());
            }
            JsonNode r = Json.parse(out.toString(StandardCharsets.UTF_8).strip());
            double v = Math.max(0, Math.min(1, r.path("value").asDouble(0)));
            String label = r.path("label").asString(v >= 0.5 ? ScoreResult.PASS : ScoreResult.FAIL);
            String reason = SecretRedactor.global().redact(r.path("reason").asString(""));
            return new ScoreResult(v, label, reason, Map.of("sandbox", image != null ? "container:" + image : "process"));
        } catch (IOException e) {
            return ScoreResult.error("custom scorer failed to start: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ScoreResult.error("interrupted");
        } catch (RuntimeException e) {
            return ScoreResult.error("custom scorer output was not valid JSON");
        } finally {
            if (dir != null) {
                try (var s = Files.walk(dir)) {
                    s.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
                } catch (IOException ignored) {
                    // best effort
                }
            }
        }
    }

    private static void copyLimited(InputStream in, ByteArrayOutputStream out) {
        byte[] buf = new byte[8192];
        try (in) {
            int n;
            while ((n = in.read(buf)) > 0) {
                if (out.size() + n <= MAX_OUTPUT) {
                    out.write(buf, 0, n);
                }
            }
        } catch (IOException ignored) {
            // process ended
        }
    }
}
