package com.lazydevs.agents.server.service;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.lazydevs.agents.eval.scoring.Scorer;
import com.lazydevs.agents.eval.scoring.ScorerRegistry;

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
