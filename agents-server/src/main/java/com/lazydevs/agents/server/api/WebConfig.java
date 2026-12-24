package com.lazydevs.agents.server.api;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

/**
 * Serves the web UI from the agents-ui jar (classpath:/ui/) and, when asked, lets UIs on other origins call the API.
 * With agents.ui.enabled=false the server is API only, for customers who bring their own UI.
 */
@Configuration
@ConditionalOnWebApplication
public class WebConfig {

    @Configuration
    @ConditionalOnWebApplication
    @ConditionalOnProperty(name = "agents.ui.enabled", havingValue = "true", matchIfMissing = true)
    static class Ui implements WebMvcConfigurer {

        private static final ClassPathResource INDEX = new ClassPathResource("ui/index.html");

        @Override
        public void addViewControllers(ViewControllerRegistry registry) {
            if (INDEX.exists()) registry.addViewController("/").setViewName("forward:/index.html");
        }

        @Override
        public void addResourceHandlers(ResourceHandlerRegistry registry) {
            // File names under assets/ contain a content hash, so they never change; index.html must be revalidated.
            registry.addResourceHandler("/assets/**").addResourceLocations("classpath:/ui/assets/")
                    .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());
            registry.addResourceHandler("/**").addResourceLocations("classpath:/ui/").setCacheControl(CacheControl.noCache())
                    .resourceChain(true).addResolver(new PathResourceResolver() {
                        @Override
                        protected Resource getResource(String path, Resource location) throws IOException {
                            Resource file = super.getResource(path, location);
                            if (file != null) return file;
                            // Page URLs such as /agents/claims-intake are routes inside the UI. API paths, missing
                            // files and mistyped probes, which must not look healthy, stay 404.
                            boolean page = !path.startsWith("api/") && !path.matches("healthz?(/.*)?") && !path.substring(path.lastIndexOf('/') + 1).contains(".");
                            return page && INDEX.exists() ? INDEX : null;
                        }
                    });
        }
    }

    /**
     * Runs before authentication, because browsers send CORS preflights without credentials. Only the listed origins
     * are allowed, "*" is refused, and cookies are never accepted across origins: callers send an API key.
     */
    @Bean
    @ConditionalOnExpression("!'${agents.api.cors-origins:}'.isBlank()")
    FilterRegistrationBean<CorsFilter> corsFilter(@Value("${agents.api.cors-origins}") List<String> origins) {
        for (String o : origins) {
            if (!o.matches("https?://[A-Za-z0-9.-]+(:\\d{1,5})?")) {
                throw new IllegalStateException("agents.api.cors-origins must be a list of origins such as https://ui.example.com, not " + o);
            }
        }
        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(origins);
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        cors.setExposedHeaders(List.of("Location"));
        cors.setAllowCredentials(false);
        cors.setMaxAge(Duration.ofHours(1));
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        var bean = new FilterRegistrationBean<>(new CorsFilter(source));
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return bean;
    }
}
