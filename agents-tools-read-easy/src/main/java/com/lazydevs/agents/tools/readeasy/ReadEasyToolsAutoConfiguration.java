package com.lazydevs.agents.tools.readeasy;

import java.nio.file.Path;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;

/** Offers the configured Read-Easy queries as tools. With no agents.read-easy.tools it offers none. */
@AutoConfiguration
@EnableConfigurationProperties(ReadEasyProperties.class)
public class ReadEasyToolsAutoConfiguration {

    /** Not lazy, so a mistake in the configuration stops startup instead of surfacing in an agent's run. */
    @Bean
    @Lazy(false)
    @ConditionalOnMissingBean
    ReadEasyToolProvider readEasyToolProvider(ReadEasyProperties props, ResourceLoader resources, Environment env) {
        return new ReadEasyToolProvider(props, resources, Path.of(env.getProperty("agents.home", ".")), env.getProperty("spring.datasource.url"), System::getenv);
    }
}
