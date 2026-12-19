package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroup;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * The health checks: whether Postfly runs (liveness), and whether it can take requests (readiness),
 * which it cannot without its database.
 */
@IntegrationTest
class HealthTests {

    private static final String LIVENESS = "/actuator/health/liveness";
    private static final String READINESS = "/actuator/health/readiness";
    private static final String UP = "{\"status\":\"UP\"}";
    private static final String DOWN = "{\"status\":\"DOWN\"}";
    private static final Duration PATIENCE = Duration.ofSeconds(20);

    @Autowired private MockMvcTester mvc;

    @Autowired private HealthEndpointGroups groups;

    @Autowired private JdbcConnectionDetails database;

    @Autowired private JdbcClient jdbc;

    private final HttpClient http =
            HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();

    /** Nobody signs in for them, so they say no more than up or down. */
    @ParameterizedTest
    @ValueSource(strings = {LIVENESS, READINESS})
    void checkIsOpenToEveryoneAndSaysOnlyItsStatus(String path) {
        assertThat(mvc.get().uri(path)).hasStatusOk().bodyJson().isStrictlyEqualTo(UP);
    }

    @Test
    void readinessAsksTheDatabaseAndLivenessDoesNot() {
        HealthEndpointGroup readiness = groups.get("readiness");
        HealthEndpointGroup liveness = groups.get("liveness");

        assertThat(readiness.isMember("readinessState")).isTrue();
        assertThat(readiness.isMember("db")).isTrue();
        assertThat(liveness.isMember("livenessState")).isTrue();
        assertThat(liveness.isMember("db")).isFalse();
    }

    /** For a check that knows only /actuator/health: it is down whenever readiness is. */
    @Test
    void healthAsAWholeAsksWhatReadinessAsks() {
        HealthEndpointGroup whole = groups.getPrimary();

        assertThat(whole.isMember("readinessState")).isTrue();
        assertThat(whole.isMember("db")).isTrue();
    }

    /**
     * A Postfly whose database is gone cannot take a webhook, but a restart would not bring the
     * database back. Once the database is there again, so is Postfly.
     */
    @Test
    void postflyWithoutItsDatabaseIsNotReadyAndStillLives() throws Exception {
        String name = "health_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.sql("CREATE DATABASE " + name).update();
        Map<String, Object> settings = SecondPostfly.settings(database);
        settings.put(
                "POSTFLY_DATABASE_URL",
                database.getJdbcUrl().replaceFirst("(jdbc:postgresql://[^/]+/)[^?]*", "$1" + name));
        // So that a check does not wait 30 seconds for a connection, as a request would.
        settings.put("spring.datasource.hikari.connection-timeout", "1000");
        try (ConfigurableApplicationContext postfly =
                new SpringApplicationBuilder(PostflyApplication.class).properties(settings).run()) {
            URI base =
                    URI.create(
                            "http://127.0.0.1:"
                                    + postfly.getEnvironment()
                                            .getRequiredProperty("local.server.port"));
            assertThat(get(base, READINESS).statusCode()).isEqualTo(200);

            jdbc.sql("ALTER DATABASE " + name + " ALLOW_CONNECTIONS false").update();
            jdbc.sql("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = ?")
                    .param(name)
                    .query()
                    .listOfRows();

            HttpResponse<String> readiness = get(base, READINESS);
            assertThat(readiness.statusCode()).isEqualTo(503);
            assertThat(readiness.body()).isEqualTo(DOWN);
            HttpResponse<String> liveness = get(base, LIVENESS);
            assertThat(liveness.statusCode()).isEqualTo(200);
            assertThat(liveness.body()).isEqualTo(UP);
            HttpResponse<String> health = get(base, "/actuator/health");
            assertThat(health.statusCode()).isEqualTo(503);
            assertThat(health.body())
                    .isEqualTo("{\"groups\":[\"liveness\",\"readiness\"],\"status\":\"DOWN\"}");

            jdbc.sql("ALTER DATABASE " + name + " ALLOW_CONNECTIONS true").update();
            long until = System.nanoTime() + PATIENCE.toNanos();
            int status;
            do {
                status = get(base, READINESS).statusCode();
            } while (status != 200 && System.nanoTime() < until);
            assertThat(status).as("ready again").isEqualTo(200);
        } finally {
            jdbc.sql("DROP DATABASE " + name + " WITH (FORCE)").update();
        }
    }

    private HttpResponse<String> get(URI base, String path) throws Exception {
        return http.send(
                HttpRequest.newBuilder(base.resolve(path)).timeout(PATIENCE).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
