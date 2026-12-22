package dev.agentrel.core.target;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import dev.agentrel.core.config.TargetSpec;

/** Maps a target type in config to the adapter that builds it. */
public final class TargetRegistry {

    private final Map<String, Function<TargetSpec, Target>> factories = new ConcurrentHashMap<>();

    public TargetRegistry() {
        register("http", HttpTarget::new);
    }

    public TargetRegistry register(String type, Function<TargetSpec, Target> factory) {
        factories.put(type, factory);
        return this;
    }

    public Target create(TargetSpec spec) {
        Function<TargetSpec, Target> f = factories.get(spec.type());
        if (f == null) {
            throw new IllegalArgumentException("Unknown target type '" + spec.type() + "'. Known: " + factories.keySet());
        }
        return f.apply(spec);
    }
}
