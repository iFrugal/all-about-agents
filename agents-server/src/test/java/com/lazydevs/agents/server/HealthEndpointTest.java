package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.api.health.HealthCheck;
import com.lazydevs.agents.store.jdbc.JdbcHealthCheck;
import com.lazydevs.agents.store.jdbc.JdbcStoresAutoConfiguration;

/** The health endpoints over HTTP, without credentials, with the web UI on and off. */
class HealthEndpointTest {

    static final String UP = "{\"status\":\"up\",\"checks\":{\"database\":\"up\"}}";
    static final String DOWN = "{\"status\":\"down\",\"checks\":{\"database\":\"down\"}}";

    @Import(StoppableDatabase.class)
    abstract static class Endpoints {

        @TempDir static Path home;

        @LocalServerPort int port;
        @Autowired JdbcClient jdbc;
        final HttpClient http = HttpClient.newHttpClient();

        static void common(DynamicPropertyRegistry r, String db) {
            TestDb.use(r, db);
            r.add("agents.workspace", () -> home.toString());
            r.add("agents.home", () -> home.toString());
        }

        @AfterEach
        void start() {
            StoppableDatabase.stopped = false;
        }

        HttpResponse<String> call(String method, String path) throws Exception {
            return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Accept", "text/html")
                    .method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        }

        /** Results are reused for about two seconds, so a change shows after that. */
        void awaitHealth(int status, String body) throws Exception {
            long until = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            HttpResponse<String> r;
            do {
                r = call("GET", "/health");
                if (r.statusCode() == status) break;
                Thread.sleep(100);
            } while (System.nanoTime() < until);
            assertThat(r.statusCode()).isEqualTo(status);
            assertThat(r.body()).isEqualTo(body);
        }

        @Test
        void upIsJsonForGetAndHeadOnBothPaths() throws Exception {
            awaitHealth(200, UP);
            for (String path : new String[] {"/health", "/healthz"}) {
                var get = call("GET", path);
                assertThat(get.statusCode()).isEqualTo(200);
                assertThat(get.body()).isEqualTo(UP);
                assertThat(get.headers().firstValue("Content-Type")).hasValue("application/json");
                assertThat(get.headers().firstValue("Cache-Control")).hasValue("no-store");
                var head = call("HEAD", path);
                assertThat(head.statusCode()).isEqualTo(200);
                assertThat(head.body()).isEmpty();
            }
        }

        @Test
        void aStoppedDatabaseIsDownButTheProcessIsLive() throws Exception {
            awaitHealth(200, UP);
            StoppableDatabase.stopped = true;
            awaitHealth(503, DOWN);
            var alias = call("GET", "/healthz");
            assertThat(alias.statusCode()).isEqualTo(503);
            assertThat(alias.headers().firstValue("Cache-Control")).hasValue("no-store");
            assertThat(call("HEAD", "/health").statusCode()).isEqualTo(503);

            var live = call("GET", "/health/live");
            assertThat(live.statusCode()).isEqualTo(200);
            assertThat(live.body()).isEqualTo("{\"status\":\"up\"}");
            assertThat(live.headers().firstValue("Content-Type")).hasValue("application/json");
            assertThat(live.headers().firstValue("Cache-Control")).hasValue("no-store");

            StoppableDatabase.stopped = false;
            awaitHealth(200, UP);
        }

        @Test
        void aMissingTableIsDown() throws Exception {
            jdbc.sql("alter table agents rename to agents_away").update();
            try {
                awaitHealth(503, DOWN);
            } finally {
                jdbc.sql("alter table agents_away rename to agents").update();
            }
            awaitHealth(200, UP);
        }

        @Test
        void otherPathsBelowHealthAreNotFound() throws Exception {
            for (String path : new String[] {"/health/", "/health/other", "/health/live/x", "/healthz/", "/healthz/x"}) {
                assertThat(call("GET", path).statusCode()).as(path).isEqualTo(404);
            }
        }
    }

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
            "spring.datasource.url=jdbc:h2:mem:healthui;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "agents.api.token=test-admin-token-123456"})
    class WithUi extends Endpoints {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry r) {
            common(r, "healthui");
        }

        /** The UI's own page URLs still open the UI. Builds with -DskipUi have no page to serve. */
        @Test
        void pagesOfTheUiStillOpen() throws Exception {
            assertThat(call("GET", "/agents").statusCode()).isEqualTo(new ClassPathResource("ui/index.html").exists() ? 200 : 404);
        }
    }

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
            "spring.datasource.url=jdbc:h2:mem:healthapi;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "agents.api.token=test-admin-token-123456", "agents.ui.enabled=false"})
    class WithoutUi extends Endpoints {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry r) {
            common(r, "healthapi");
        }
    }

    /** Only a bean of the same name replaces the database check; any other one is added to it. */
    @Test
    void theDatabaseCheckBacksOffOnlyForABeanOfItsName() {
        var context = new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(JdbcStoresAutoConfiguration.class))
                .withInitializer(c -> c.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()))
                .withBean(JdbcTemplate.class, () -> new JdbcTemplate(new DriverManagerDataSource()));
        context.withBean("queue", HealthCheck.class, () -> new Named("queue"))
                .run(c -> assertThat(c.getBeansOfType(HealthCheck.class)).containsOnlyKeys("queue", "databaseHealthCheck")
                        .extractingByKey("databaseHealthCheck").isInstanceOf(JdbcHealthCheck.class));
        context.withBean("databaseHealthCheck", HealthCheck.class, () -> new Named("database"))
                .run(c -> assertThat(c.getBeansOfType(HealthCheck.class)).containsOnlyKeys("databaseHealthCheck")
                        .extractingByKey("databaseHealthCheck").isInstanceOf(Named.class));
    }

    record Named(String name) implements HealthCheck {
        @Override public void check() {}
    }

    /** Puts a switch in front of the real DataSource. */
    @TestConfiguration
    static class StoppableDatabase {

        static volatile boolean stopped;

        @Bean
        static BeanPostProcessor stoppable() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof DataSource ds ? new DelegatingDataSource(ds) {
                        @Override
                        public Connection getConnection() throws SQLException {
                            if (stopped) throw new SQLException("The database is stopped");
                            return super.getConnection();
                        }
                    } : bean;
                }
            };
        }
    }
}
