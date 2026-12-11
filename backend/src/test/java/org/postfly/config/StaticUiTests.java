package org.postfly.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@IntegrationTest
class StaticUiTests {

    @Autowired private MockMvcTester mvc;

    @Test
    void rootServesIndexHtml() {
        // Spring Boot forwards "/" to index.html inside the server; MockMvc stops at the forward.
        assertThat(mvc.get().uri("/")).hasStatusOk().hasForwardedUrl("index.html");
    }

    @ParameterizedTest
    @CsvSource({
        "/index.html, fixture: home",
        "/events, fixture: events",
        "/events/, fixture: events",
        "/events.html, fixture: events",
        "/events/view, fixture: event view",
    })
    void cleanUrlServesItsHtmlFile(String url, String expectedBody) {
        assertThat(mvc.get().uri(url))
                .hasStatusOk()
                .hasContentTypeCompatibleWith(MediaType.TEXT_HTML)
                .hasHeader("Cache-Control", "no-cache")
                .bodyText()
                .contains(expectedBody);
    }

    @Test
    void otherFilesAreServedUnderTheirOwnName() {
        assertThat(mvc.get().uri("/events.txt"))
                .hasStatusOk()
                .hasContentTypeCompatibleWith(MediaType.TEXT_PLAIN)
                .bodyText()
                .contains("fixture: events payload");
        assertThat(mvc.get().uri("/brand/logo.svg"))
                .hasStatusOk()
                .hasContentTypeCompatibleWith("image/svg+xml");
    }

    @Test
    void contentHashedAssetsAreCachedForAYear() {
        assertThat(mvc.get().uri("/_next/static/chunks/app.js"))
                .hasStatusOk()
                .hasHeader("Cache-Control", "max-age=31536000, public, immutable")
                .bodyText()
                .contains("fixture: script");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/does-not-exist", "/events/does-not-exist", "/_next/static/gone.js"})
    void unknownPathGetsTheNotFoundPageWithStatus404(String url) {
        assertThat(mvc.get().uri(url))
                .hasStatus(HttpStatus.NOT_FOUND)
                .hasContentTypeCompatibleWith(MediaType.TEXT_HTML)
                .bodyText()
                .contains("fixture: not found page");
    }

    /** The ingest endpoint takes no GET. A browser that opens an ingest URL gets no UI page. */
    @ParameterizedTest
    @ValueSource(strings = {"/in/leak", "/in/leak.html", "/in/does-not-exist"})
    void ingestUrlsNeverReachTheUi(String url) {
        assertThat(mvc.get().uri(url))
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
                .bodyText()
                .doesNotContain("fixture");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/in", "/in/", "/in/deep/leak", "/in/deep/leak.html", "/in/a/b/c"})
    void otherPathsUnderTheIngestPrefixNeverReachTheUi(String url) {
        assertThat(mvc.get().uri(url))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyText()
                .doesNotContain("fixture");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/leak", "/api/leak.html", "/api/does-not-exist"})
    @WithMockUser
    void apiPathsNeverReachTheUiEvenWhenSignedIn(String url) {
        assertThat(mvc.get().uri(url))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyText()
                .doesNotContain("fixture");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/leak", "/actuator/leak.html"})
    void actuatorPathsNeverReachTheUi(String url) {
        assertThat(mvc.get().uri(url))
                .hasStatus(HttpStatus.UNAUTHORIZED)
                .bodyText()
                .doesNotContain("fixture");
    }
}
