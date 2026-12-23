package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.api.store.ReviewStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.server.review.ReviewService;
import tools.jackson.databind.JsonNode;

/** Review items go to named reviewers, several per item, and their agreement with each other is measured. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:reviewers;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000"})
class ReviewersTest {

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-reviewers");
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "reviewers");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired ReviewStore store;
    @Autowired ReviewService reviews;
    final HttpClient http = HttpClient.newHttpClient();
    static final String ADMIN = "test-admin-token-123456";

    HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** A reviewer key, and the name the platform records for it. */
    record Reviewer(String key, String actor) {}

    Reviewer reviewer(String name) throws Exception {
        String key = Json.parse(call("POST", "/api/v1/keys", ADMIN, "{\"name\":\"" + name + "\",\"role\":\"REVIEWER\"}").body()).path("key").asString();
        String actor = Json.parse(call("GET", "/api/v1/me", key, null).body()).path("name").asString();
        return new Reviewer(key, actor);
    }

    @Test
    void itemsGoToReviewersAndTheirAgreementIsMeasured() throws Exception {
        for (int i = 1; i <= 4; i++) {
            store.enqueue("default", new ReviewStore.Item("rv_" + i, "exp_1", "case-" + i, 1, "quality", "judge-a", true, 0.9, "ok",
                    ReviewStore.Status.OPEN));
        }
        Reviewer ann = reviewer("ann"), ben = reviewer("ben"), cat = reviewer("cat");
        assertThat(ann.actor()).isNotBlank();

        var bad = call("POST", "/api/v1/reviews/assign", ADMIN, "{\"reviewers\":[\"" + ann.actor() + "\"],\"perItem\":2}");
        assertThat(bad.statusCode()).isEqualTo(400);
        assertThat(bad.body()).contains("only 1 were named");
        assertThat(call("POST", "/api/v1/reviews/assign", ann.key(), "{\"reviewers\":[\"x\"]}").statusCode()).isEqualTo(403);

        String body = "{\"reviewers\":[\"" + ann.actor() + "\",\"" + ben.actor() + "\",\"" + cat.actor() + "\"],\"perItem\":2}";
        var assigned = Json.parse(call("POST", "/api/v1/reviews/assign", ADMIN, body).body());
        assertThat(assigned.path("assigned").asInt()).isEqualTo(8);
        assertThat(assigned.path("items").asInt()).isEqualTo(4);
        // Assigning again adds nothing; the load is balanced (8 over 3 people: 3, 3, 2).
        assertThat(Json.parse(call("POST", "/api/v1/reviews/assign", ADMIN, body).body()).path("assigned").asInt()).isZero();
        JsonNode report = Json.parse(call("GET", "/api/v1/reviews/agreement", ADMIN, null).body());
        assertThat(report.path("assignedTo").path(ann.actor()).asInt() + report.path("assignedTo").path(ben.actor()).asInt()
                + report.path("assignedTo").path(cat.actor()).asInt()).isEqualTo(8);
        assertThat(report.path("items").asInt()).isZero();
        assertThat(report.path("agreement").isNull()).isTrue();

        // Everyone labels what they were given: ann and ben pass everything, cat fails everything.
        for (Reviewer r : new Reviewer[] {ann, ben, cat}) {
            JsonNode mine = Json.parse(call("GET", "/api/v1/reviews/mine", r.key(), null).body());
            assertThat(mine.size()).isBetween(2, 3);
            for (JsonNode item : mine) {
                var res = call("PUT", "/api/v1/reviews/" + item.path("id").asString() + "/label", r.key(), "{\"pass\":" + (r != cat) + "}");
                assertThat(res.statusCode()).isEqualTo(200);
            }
            assertThat(Json.parse(call("GET", "/api/v1/reviews/mine", r.key(), null).body())).isEmpty();
        }
        report = Json.parse(call("GET", "/api/v1/reviews/agreement", ADMIN, null).body());
        assertThat(report.path("items").asInt()).isEqualTo(4);
        assertThat(report.path("pairs")).isNotEmpty();
        for (JsonNode pair : report.path("pairs")) {
            boolean withCat = pair.path("a").asString().equals(cat.actor()) || pair.path("b").asString().equals(cat.actor());
            assertThat(pair.path("agreement").asDouble()).isEqualTo(withCat ? 0.0 : 1.0);
        }
        int catItems = report.path("assignedTo").path(cat.actor()).asInt();
        assertThat(report.path("disagreements")).hasSize(catItems);
        assertThat(report.path("agreement").asDouble()).isEqualTo((4.0 - catItems) / 4);
        assertThat(report.path("fleissKappa").asDouble()).isLessThan(0.5);
        assertThat(call("GET", "/api/v1/reviews/agreement?judgeKey=other", ADMIN, null).body()).contains("\"items\":0");
        // Asking for a third reviewer per item gives each labeled item to the one person who has not seen it.
        String three = body.replace("\"perItem\":2", "\"perItem\":3");
        assertThat(Json.parse(call("POST", "/api/v1/reviews/assign", ADMIN, three).body()).path("assigned").asInt()).isEqualTo(4);
        assertThat(call("GET", "/api/v1/audit?limit=50", ADMIN, null).body()).contains("review.assign");
    }
}
