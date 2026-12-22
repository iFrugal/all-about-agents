package com.lazydevs.agents.server;

import java.util.UUID;

import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * The database of a Spring test: the in-memory H2 set in the test's properties, or real Postgres when
 * AGENTS_TEST_PG_URL is set (CI does). On Postgres each test class gets a fresh schema, created by Flyway.
 */
public final class TestDb {

    private TestDb() {}

    public static void use(DynamicPropertyRegistry r, String name) {
        String url = System.getenv("AGENTS_TEST_PG_URL");
        if (url == null || url.isBlank()) return;
        String schema = name + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        r.add("spring.datasource.url", () -> url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema);
        r.add("spring.datasource.username", () -> System.getenv().getOrDefault("AGENTS_TEST_PG_USER", ""));
        r.add("spring.datasource.password", () -> System.getenv().getOrDefault("AGENTS_TEST_PG_PASSWORD", ""));
        r.add("spring.flyway.schemas", () -> schema);
        // Spring keeps each test class's context, and its pool, open. Idle connections are let go so that the
        // cached contexts together stay under Postgres's connection limit.
        r.add("spring.datasource.hikari.minimum-idle", () -> "0");
        r.add("spring.datasource.hikari.idle-timeout", () -> "10000");
    }
}
