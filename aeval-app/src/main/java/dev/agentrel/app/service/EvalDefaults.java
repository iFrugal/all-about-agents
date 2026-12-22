package dev.agentrel.app.service;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import dev.agentrel.core.scoring.Scorer;
import dev.agentrel.core.scoring.ScorerRegistry;

/** Default wiring of the eval engine's seams; declare a bean of the same type to replace one. */
@Configuration(proxyBeanMethods = false)
public class EvalDefaults {

    /** Built-in scorers, ServiceLoader plugins, then every Scorer bean (a bean with a built-in's type replaces it). */
    @Bean
    @ConditionalOnMissingBean
    ScorerRegistry scorerRegistry(List<Scorer> scorers) {
        return ScorerRegistry.of(scorers);
    }
}
