package org.postfly.instance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.assertNotFound;
import static org.postfly.ApiAnswers.assertRefused;
import static org.postfly.ApiAnswers.bodyOf;
import static org.postfly.ApiAnswers.textOf;

import jakarta.servlet.http.Cookie;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.postfly.retention.RetentionSettings;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

/** What the API says of the instance, and who may ask. */
@IntegrationTest
class InstanceEndpointTests {

    private static final String NO_PARAMETERS = "This URL takes no parameters.";

    @Autowired private MockMvcTester mvc;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    @Autowired private RetentionSettings retention;

    @Value("${postfly.version}")
    private String version;

    private Cookie session;

    @BeforeEach
    void setUpTheInstance() {
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    @Test
    void answerHasTheVersionOfTheBuildAndTheSettings() {
        MvcTestResult result =
                TestAdmin.signedIn(mvc.get().uri("/api/instance"), session).exchange();

        assertThat(result).hasStatusOk();
        JsonNode instance = bodyOf(result);
        List<String> fields = new ArrayList<>();
        instance.propertyNames().forEach(fields::add);
        assertThat(fields).containsExactly("version", "publicUrl", "retentionDays");
        assertThat(instance.get("version").stringValue())
                .isEqualTo(version)
                .matches("\\d+\\.\\d+\\.\\d+(-SNAPSHOT)?");
        // Nothing sets the address for the tests, so it is the one of a start on this machine.
        assertThat(instance.get("publicUrl").stringValue()).isEqualTo("http://localhost:8080");
        assertThat(instance.get("retentionDays").isInt()).isTrue();
        assertThat(instance.get("retentionDays").intValue()).isEqualTo(retention.days());
    }

    @Test
    void answerHasTheSettingsAsTheyAreSet() {
        InstanceController controller =
                new InstanceController(
                        "1.2.3",
                        PublicUrl.parse("https://postfly.example.test/"),
                        new RetentionSettings(7, LocalTime.of(4, 30)));

        // The address without the slash at its end.
        assertThat(controller.getInstance())
                .isEqualTo(new InstanceView("1.2.3", "https://postfly.example.test", 7));
    }

    /** The web app shows the URL of a source by putting {@code /in/} and its slug after it. */
    @Test
    void webhookSentToTheAddressAndTheSlugOfASourceArrives() {
        String slug = data.source("orders").getSlug();
        String publicUrl =
                bodyOf(TestAdmin.signedIn(mvc.get().uri("/api/instance"), session).exchange())
                        .get("publicUrl")
                        .stringValue();
        String path = (publicUrl + "/in/" + slug).substring("http://localhost:8080".length());

        assertThat(mvc.post().uri(path).content("{}").exchange()).hasStatusOk();
        assertThat(jdbc.sql("SELECT count(*) FROM events").query(Long.class).single()).isEqualTo(1);
    }

    // What the URL takes

    @Test
    void parameterIsRefused() {
        assertRefused(
                TestAdmin.signedIn(mvc.get().uri("/api/instance?fields=version"), session)
                        .exchange(),
                "fields",
                NO_PARAMETERS);
        assertRefused(
                TestAdmin.signedIn(mvc.get().uri("/api/instance?x"), session).exchange(),
                "x",
                NO_PARAMETERS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE"})
    void urlOfTheInstanceTakesGetOnly(String method) {
        MvcTestResult result =
                TestAdmin.signedIn(
                                mvc.method(HttpMethod.valueOf(method)).uri("/api/instance"),
                                session)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("method_not_allowed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/instance/version", "/api/instance.json", "/api/instances"})
    void urlBelowOrBesideTheInstanceIs404(String uri) {
        assertNotFound(
                TestAdmin.signedIn(mvc.get().uri(uri), session).exchange(),
                "The API has nothing at this URL.");
    }

    // Who may

    @Test
    void apiKeyCanReadTheInstance() {
        String key = TestAdmin.createKey(mvc, session);

        MvcTestResult result =
                mvc.get()
                        .uri("/api/instance")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.OK)
                .bodyJson()
                .extractingPath("$.version")
                .isEqualTo(version);
    }

    /** The version says which faults a Postfly has. It is told to those who are let in. */
    @Test
    void nobodyReadsTheInstanceWithoutSigningInOrAKey() {
        MvcTestResult result = mvc.get().uri("/api/instance").exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("unauthenticated");
        assertThat(textOf(result))
                .doesNotContain(version)
                .doesNotContain("version")
                .doesNotContain("localhost");
    }

    @Test
    void keyThatWasRevokedReadsNothingOfTheInstance() {
        String key = TestAdmin.createKey(mvc, session);
        jdbc.sql("UPDATE api_keys SET revoked_at = now()").update();

        MvcTestResult result =
                mvc.get()
                        .uri("/api/instance")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + key)
                        .exchange();

        assertThat(result)
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyJson()
                .extractingPath("$.error.code")
                .isEqualTo("invalid_api_key");
        assertThat(textOf(result)).doesNotContain("version").doesNotContain("localhost");
    }
}
