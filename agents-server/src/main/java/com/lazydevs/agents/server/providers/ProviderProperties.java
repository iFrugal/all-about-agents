package com.lazydevs.agents.server.providers;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** agents.providers in application.yaml or in ${AGENTS_HOME}/providers.yaml. */
@ConfigurationProperties(prefix = "agents")
public record ProviderProperties(List<ProviderConfig> providers) {
    public ProviderProperties {
        providers = providers == null ? List.of() : List.copyOf(providers);
    }
}
