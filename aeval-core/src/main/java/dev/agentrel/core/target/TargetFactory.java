package dev.agentrel.core.target;

import dev.agentrel.core.config.TargetSpec;

/**
 * Builds the adapter for one target {@code type} in config. Implementations are found with {@link java.util.ServiceLoader}
 * ({@code META-INF/services/dev.agentrel.core.target.TargetFactory}) or registered as Spring beans, so a new kind of
 * agent under test needs no edit to the engine or the app.
 */
public interface TargetFactory {

    /** Type name used in config, for example "http". */
    String type();

    Target create(TargetSpec spec, TargetContext ctx);
}
