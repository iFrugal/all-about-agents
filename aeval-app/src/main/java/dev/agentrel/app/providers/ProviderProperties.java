package dev.agentrel.app.providers;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** aeval.providers in application.yaml or in ${AEVAL_HOME}/providers.yaml. */
@ConfigurationProperties(prefix = "aeval")
public record ProviderProperties(List<ProviderConfig> providers) {
    public ProviderProperties {
        providers = providers == null ? List.of() : List.copyOf(providers);
    }
}
