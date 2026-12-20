package org.postfly.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.PostflyApplication;
import org.postfly.SecondPostfly;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.endpoint.web.PathMappedEndpoints;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The metrics at {@code /actuator/prometheus}, open to their token and to nothing else. */
@IntegrationTest
class MetricsEndpointTests {

    private static final String METRICS = "/actuator/prometheus";

    @Autowired private MockMvcTester mvc;

    @Autowired private TestData data;

    @Autowired private JdbcConnectionDetails database;

    @Autowired private PathMappedEndpoints endpoints;

    @Value("${POSTFLY_METRICS_TOKEN}")
    private String token;

    @Value("${postfly.ingest.max-body-bytes}")
    private int maxBodyBytes;

    @BeforeEach
    void startOver() {
        data.deleteEverything();
    }

    @Test
    void tokenReadsEveryMetricOfPostfly() {
        String body = scrape();

        assertThat(body)
                .contains("# TYPE postfly_events_received_total counter")
                .contains("# TYPE postfly_deliveries_total counter")
                .contains("postfly_deliveries_total{state=\"pending\"}")
                .contains("postfly_deliveries_total{state=\"filtered\"}")
                .contains("postfly_deliveries_total{state=\"in_flight\"}")
                .contains("postfly_deliveries_total{state=\"retrying\"}")
                .contains("postfly_deliveries_total{state=\"succeeded\"}")
                .contains("postfly_deliveries_total{state=\"failed\"}")
                .contains("# TYPE postfly_delivery_duration_seconds histogram")
                .contains("postfly_delivery_duration_seconds_bucket{le=\"60.0\"}")
                .contains("postfly_delivery_duration_seconds_bucket{le=\"+Inf\"}")
                .contains("postfly_delivery_duration_seconds_count ")
                .contains("# TYPE postfly_queue_due gauge")
                .contains("postfly_queue_due 0.0")
                .contains("# TYPE postfly_queue_oldest_due_seconds gauge")
                .contains("postfly_queue_oldest_due_seconds 0.0");
    }

    @Test
    void webhooksAreCountedBySourceIdAndTheSlugIsNowhere() {
        Source source = data.source("metrics-slug-b5e2");

        assertThat(webhook("metrics-slug-b5e2", "{\"type\": \"order.paid\"}".getBytes()))
                .hasStatusOk();
        assertThat(webhook("metrics-slug-b5e2", new byte[maxBodyBytes + 1]))
                .hasStatus(HttpStatus.CONTENT_TOO_LARGE);
        assertThat(webhook("metrics-slug-that-is-not-there", new byte[1]))
                .hasStatus(HttpStatus.NOT_FOUND);

        String body = scrape();
        assertThat(body)
                .contains(
                        "postfly_events_received_total{result=\"accepted\",source=\"%s\"} 1.0"
                                .formatted(source.getId()))
                .contains(
                        "postfly_events_received_total{result=\"rejected\",source=\"%s\"} 1.0"
                                .formatted(source.getId()))
                .doesNotContain("metrics-slug");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "Bearer",
                "Bearer ",
                "Bearer wrong-token-of-the-tests-0123456789abcdef",
                "Basic cG9zdGZseTpwb3N0Zmx5",
                "postfly-test-metrics-token-not-for-prod"
            })
    void nothingButTheTokenReadsTheMetrics(String authorization) {
        MockMvcTester.MockMvcRequestBuilder request = mvc.get().uri(METRICS);
        if (!authorization.isEmpty()) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }

        assertThat(request).hasStatus(HttpStatus.UNAUTHORIZED).body().isEmpty();
    }

    /** The metrics are for a program that watches Postfly, not for whoever may use the API. */
    @Test
    void neitherASignInNorAnApiKeyReadsTheMetrics() {
        Cookie session = TestAdmin.setUp(mvc);
        String key = TestAdmin.createKey(mvc, session);

        assertThat(mvc.get().uri(METRICS).cookie(session)).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(mvc.get().uri(METRICS).header(HttpHeaders.AUTHORIZATION, "Bearer " + key))
                .hasStatus(HttpStatus.UNAUTHORIZED);
    }

    /** The token opens the metrics and nothing else of the actuator. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "/actuator",
                "/actuator/metrics",
                "/actuator/metrics/postfly.deliveries",
                "/actuator/env",
                "/actuator/configprops",
                "/actuator/prometheus/",
                "/actuator/prometheus.txt",
                "/actuator/prometheus/anything"
            })
    void tokenOpensNothingElseOfTheActuator(String path) {
        assertThat(mvc.get().uri(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .hasStatus(HttpStatus.UNAUTHORIZED);
    }

    /**
     * Only the health and the metrics are served at all, so that a mistake in the rules of {@code
     * SecurityConfig} shows nothing more of the actuator.
     */
    @Test
    void onlyTheHealthAndTheMetricsAreServed() {
        assertThat(endpoints.getAllRootPaths()).containsExactlyInAnyOrder("health", "prometheus");
    }

    @Test
    void postflyWithoutATokenKeepsItsMetricsClosed() throws Exception {
        Map<String, Object> settings = SecondPostfly.settings(database);
        try (ConfigurableApplicationContext postfly =
                        new SpringApplicationBuilder(PostflyApplication.class)
                                .properties(settings)
                                // Above the setting of the tests, which every Postfly here reads.
                                .run("--POSTFLY_METRICS_TOKEN=");
                HttpClient http = HttpClient.newHttpClient()) {
            assertThat(postfly.getBean(MetricsToken.class).isSet()).isFalse();
            URI metrics =
                    URI.create(
                            "http://127.0.0.1:%s%s"
                                    .formatted(
                                            postfly.getEnvironment()
                                                    .getRequiredProperty("local.server.port"),
                                            METRICS));

            for (String authorization : new String[] {"Bearer " + token, "Bearer ", "Bearer"}) {
                HttpResponse<String> answer =
                        http.send(
                                HttpRequest.newBuilder(metrics)
                                        .header(HttpHeaders.AUTHORIZATION, authorization)
                                        .timeout(Duration.ofSeconds(20))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertThat(answer.statusCode()).as(authorization).isEqualTo(401);
                assertThat(answer.body()).as(authorization).isEmpty();
            }
        }
    }

    private String scrape() {
        MvcTestResult result =
                mvc.get()
                        .uri(METRICS)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .exchange();
        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getContentType()).startsWith("text/plain");
        try {
            return result.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    private MvcTestResult webhook(String slug, byte[] body) {
        return mvc.post()
                .uri("/in/" + slug)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }
}
