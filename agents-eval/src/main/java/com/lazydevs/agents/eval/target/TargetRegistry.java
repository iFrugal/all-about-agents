package com.lazydevs.agents.eval.target;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import com.lazydevs.agents.eval.config.TargetSpec;

/**
 * Maps a target type in config to the factory that builds it, for one tenant. Built-in "http", then factories found
 * with ServiceLoader, then {@code extra} (for example Spring beans); a later factory for the same type wins.
 */
public final class TargetRegistry {

    private final Map<String, TargetFactory> factories = new ConcurrentHashMap<>();
    private final String tenant;

    public TargetRegistry() {
        this("default", List.of());
    }

    public TargetRegistry(String tenant, Collection<? extends TargetFactory> extra) {
        this.tenant = tenant;
        register(HttpTarget.FACTORY);
        ServiceLoader.load(TargetFactory.class).forEach(this::register);
        extra.forEach(this::register);
    }

    public TargetRegistry register(TargetFactory f) {
        factories.put(f.type(), f);
        return this;
    }

    /** Shorthand for a factory that needs only the spec. */
    public TargetRegistry register(String type, Function<TargetSpec, Target> factory) {
        return register(new TargetFactory() {
            @Override public String type() { return type; }
            @Override public Target create(TargetSpec spec, TargetContext ctx) { return factory.apply(spec); }
        });
    }

    public Target create(TargetSpec spec) {
        TargetFactory f = factories.get(spec.type());
        if (f == null) {
            throw new IllegalArgumentException("Unknown target type '" + spec.type() + "'. Known: " + new TreeMap<>(factories).keySet());
        }
        return f.create(spec, new TargetContext(tenant, this));
    }

    public java.util.Set<String> types() {
        return new java.util.TreeSet<>(factories.keySet());
    }
}
