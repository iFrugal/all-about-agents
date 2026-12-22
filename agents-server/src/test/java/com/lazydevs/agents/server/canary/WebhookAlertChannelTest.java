package com.lazydevs.agents.server.canary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.alert.AlertChannel;
import com.lazydevs.agents.api.alert.AlertChannel.Alert;
import com.lazydevs.agents.api.alert.AlertChannel.Delivery.Status;
import com.lazydevs.agents.eval.security.EgressGuard;
import com.sun.net.httpserver.HttpServer;

/** What a webhook's answer means for an alert, against a local receiver, and what a channel from before this keeps doing. */
class WebhookAlertChannelTest {

    static final String SECRET_PATH = "/services/T000/B000/notforlogs";

    final List<String> received = new CopyOnWriteArrayList<>();
    List<Integer> answers = new ArrayList<>();
    HttpServer receiver;
    WebhookAlertChannel channel;

    @BeforeEach
    void start() throws Exception {
        receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        receiver.createContext("/", x -> {
            received.add(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "do not store this answer".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(answers.get(Math.min(received.size(), answers.size()) - 1), body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        receiver.start();
        // Only a test may post to a local address over http.
        channel = new WebhookAlertChannel(new EgressGuard(List.of("127.0.0.1"), true, true), List.of(Duration.ofMillis(5), Duration.ofMillis(5)));
    }

    @AfterEach
    void stop() {
        receiver.stop(0);
    }

    Alert alert(String webhook) {
        return new Alert("al_1", "t1", "nightly", "exp_1", "EXTERNAL", "pass rate fell", webhook);
    }

    AlertChannel.Delivery deliver(Integer... answers) {
        this.answers = List.of(answers);
        return channel.deliver(alert("http://127.0.0.1:" + receiver.getAddress().getPort() + SECRET_PATH));
    }

    @Test
    void onlyATwoHundredAnswerCountsAsSent() {
        assertThat(deliver(204).status()).isEqualTo(Status.SENT);
        assertThat(received).singleElement().asString().contains("al_1").contains("pass rate fell");
    }

    @Test
    void aServerErrorIsTriedAgainAndThenFails() {
        assertThat(deliver(503, 200)).isEqualTo(new AlertChannel.Delivery(Status.SENT, "HTTP 200"));
        assertThat(received).hasSize(2);
        received.clear();
        assertThat(deliver(503)).isEqualTo(new AlertChannel.Delivery(Status.FAILED, "HTTP 503, tried 3 times"));
        assertThat(received).hasSize(3);
    }

    @Test
    void aRefusalByTheReceiverIsNotTriedAgain() {
        assertThat(deliver(404)).isEqualTo(new AlertChannel.Delivery(Status.FAILED, "HTTP 404"));
        assertThat(deliver(302).status()).as("redirects are not followed").isEqualTo(Status.FAILED);
        assertThat(received).hasSize(2);
    }

    @Test
    void noAnswerFailsWithoutTheUrl() {
        receiver.stop(0);
        var d = deliver(200);
        assertThat(d.status()).isEqualTo(Status.FAILED);
        assertThat(d.detail()).contains("no answer").contains("tried 3 times").doesNotContain("notforlogs");
    }

    @Test
    void withoutAWebhookThereIsNowhereToSendIt() {
        assertThat(channel.deliver(alert(null)).status()).isEqualTo(Status.NONE);
        assertThat(channel.deliver(alert(" ")).status()).isEqualTo(Status.NONE);
    }

    @Test
    void aHostThatIsNotListedIsRefusedAndTheSettingNamed() {
        var strict = new WebhookAlertChannel("hooks.slack.com");
        assertThat(strict.deliver(alert("https://evil.example.com" + SECRET_PATH)).status()).isEqualTo(Status.REFUSED);
        assertThat(strict.problem("https://evil.example.com" + SECRET_PATH)).contains("evil.example.com").contains("AGENTS_ALERT_HOSTS").doesNotContain("notforlogs");
        assertThat(strict.problem("https://user:pass@hooks.slack.com/x")).contains("credentials").doesNotContain("pass@");
        assertThatThrownBy(() -> new AlertSink(null, List.of(strict)).checkWebhook("https://evil.example.com/x")).hasMessageContaining("AGENTS_ALERT_HOSTS");
    }

    @Test
    void aChannelThatOnlySendsKeepsWorking() {
        var got = new ArrayList<Alert>();
        AlertChannel custom = got::add;
        assertThat(custom.deliver(alert("pager:team-a")).status()).isEqualTo(Status.SENT);
        assertThat(got).hasSize(1);
        // Its webhooks are its own business, so the built-in channel does not refuse them on its behalf.
        assertThatCode(() -> new AlertSink(null, List.of(new WebhookAlertChannel(""), custom)).checkWebhook("pager:team-a")).doesNotThrowAnyException();
    }
}
