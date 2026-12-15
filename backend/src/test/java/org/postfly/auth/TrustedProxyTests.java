package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.PostflyApplication;
import org.postfly.SecondPostfly;
import org.postfly.TestData;
import org.postfly.auth.AuthController.EmailAndPassword;
import org.postfly.common.Header;
import org.postfly.events.EventRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * What Postfly believes of the headers that a reverse proxy adds, over real HTTP. The requests of
 * these tests come from {@code 127.0.0.1}. The Postfly that all tests share trusts no proxy. A
 * second one, started here on the same database, takes {@code 127.0.0.1} for its proxy.
 */
@IntegrationTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class TrustedProxyTests {

    private static final String EMAIL = "ana@example.test";
    private static final String PASSWORD = "correct horse battery staple";
    private static final String CLIENT = "198.51.100.7, 203.0.113.9";

    private static final String TOKEN = "XSRF-TOKEN=[0-9a-f-]{36}; Path=/; ";
    private static final String SESSION =
            "postfly_session=[A-Za-z0-9_-]{43}; Path=/; Max-Age=2592000;"
                    + " Expires=[A-Za-z0-9,: ]+ GMT; ";

    @LocalServerPort private int port;

    @Autowired private JdbcConnectionDetails database;

    @Autowired private AdminAccounts accounts;

    @Autowired private EventRepository events;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    private ConfigurableApplicationContext behindAProxy;

    /** The Postfly that trusts no proxy, and the one that trusts this machine. */
    private URI direct;

    private URI proxied;

    @BeforeAll
    void startAPostflyBehindAProxy() {
        Map<String, Object> settings = SecondPostfly.settings(database);
        settings.put("POSTFLY_TRUSTED_PROXIES", "127.0.0.1");
        behindAProxy =
                new SpringApplicationBuilder(PostflyApplication.class).properties(settings).run();
        direct = URI.create("http://127.0.0.1:" + port);
        proxied = baseOf(behindAProxy);
    }

    @AfterAll
    void stopIt() {
        behindAProxy.close();
    }

    @BeforeEach
    void createTheAdmin() {
        data.deleteEverything();
        accounts.createFirst(EMAIL, PASSWORD).orElseThrow();
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // Without the setting

    /** Anyone can send these headers. From this machine too, if nobody said it is a proxy. */
    @Test
    void withoutTheSettingTheHeadersAreNotBelieved() throws Exception {
        HttpResponse<String> first = send(get(direct, "/api/auth/session", "https"));
        HttpResponse<String> signIn = send(login(direct, tokenOf(first), "https"));

        assertThat(cookies(first)).singleElement().asString().matches(TOKEN + "SameSite=Lax");
        assertThat(signIn.statusCode()).isEqualTo(200);
        assertThat(cookies(signIn))
                .hasSize(2)
                .anySatisfy(
                        cookie -> assertThat(cookie).matches(SESSION + "HttpOnly; SameSite=Lax"))
                .anySatisfy(cookie -> assertThat(cookie).matches(TOKEN + "SameSite=Lax"));
    }

    // With the setting

    @Test
    void cookiesAreSecureWhenTheProxySaysThatTheRequestCameOverHttps() throws Exception {
        HttpResponse<String> first = send(get(proxied, "/api/auth/session", "https"));
        HttpResponse<String> signIn = send(login(proxied, tokenOf(first), "https"));

        assertThat(cookies(first))
                .singleElement()
                .asString()
                .matches(TOKEN + "Secure; SameSite=Lax");
        assertThat(signIn.statusCode()).isEqualTo(200);
        assertThat(cookies(signIn))
                .hasSize(2)
                .anySatisfy(cookie ->
                        assertThat(cookie).matches(SESSION + "Secure; HttpOnly; SameSite=Lax"))
                .anySatisfy(cookie -> assertThat(cookie).matches(TOKEN + "Secure; SameSite=Lax"));
    }

    @Test
    void signOutClearsTheCookieThatWasSetOverHttps() throws Exception {
        HttpResponse<String> first = send(get(proxied, "/api/auth/session", "https"));
        HttpResponse<String> signIn = send(login(proxied, tokenOf(first), "https"));
        String token = tokenOf(signIn);
        String session = valueOf(signIn, "postfly_session");

        HttpResponse<String> signOut =
                send(
                        HttpRequest.newBuilder(proxied.resolve("/api/auth/logout"))
                                .header("X-Forwarded-Proto", "https")
                                .header(
                                        "Cookie",
                                        "XSRF-TOKEN=" + token + "; postfly_session=" + session)
                                .header("X-XSRF-TOKEN", token)
                                .POST(HttpRequest.BodyPublishers.noBody())
                                .build());

        assertThat(signOut.statusCode()).isEqualTo(204);
        assertThat(cookies(signOut))
                .contains(
                        "postfly_session=; Path=/; Max-Age=0;"
                                + " Expires=Thu, 01 Jan 1970 00:00:00 GMT; Secure; HttpOnly;"
                                + " SameSite=Lax");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http", "", "wss", "http, https"})
    void cookiesAreNotSecureWhenTheProxySaysAnythingElse(String protocol) throws Exception {
        HttpResponse<String> first = send(get(proxied, "/api/auth/session", protocol));
        HttpResponse<String> signIn = send(login(proxied, tokenOf(first), protocol));

        assertThat(cookies(first)).singleElement().asString().matches(TOKEN + "SameSite=Lax");
        assertThat(cookies(signIn))
                .hasSize(2)
                .anySatisfy(
                        cookie -> assertThat(cookie).matches(SESSION + "HttpOnly; SameSite=Lax"));
    }

    @Test
    void cookiesAreNotSecureWhenTheProxySaysNothing() throws Exception {
        HttpResponse<String> first =
                send(HttpRequest.newBuilder(proxied.resolve("/api/auth/session")).build());

        assertThat(cookies(first)).singleElement().asString().matches(TOKEN + "SameSite=Lax");
    }

    /**
     * Telling browsers to come back over HTTPS only is left to the proxy that serves HTTPS. Postfly
     * would bind the browser to that for a year, and cannot know whether that is wanted.
     */
    @Test
    void requestThatCameOverHttpsGetsNoHstsHeader() throws Exception {
        HttpResponse<String> answer = send(get(proxied, "/api/auth/session", "https"));

        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(answer.headers().firstValue("strict-transport-security")).isEmpty();
    }

    // Webhooks

    /**
     * The headers are data there. The server's own way of reading them rewrites them in the
     * request, which is why Postfly does not use it.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void webhookIsStoredWithTheHeadersThatTheProxySent(boolean behindTheProxy) throws Exception {
        data.source("orders");

        HttpResponse<String> answer = send(webhook(behindTheProxy ? proxied : direct, "orders"));

        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(cookies(answer)).isEmpty();
        assertThat(forwardedHeadersOfTheOnlyEvent())
                .containsExactlyInAnyOrder(
                        new Header("x-forwarded-for", CLIENT),
                        new Header("x-forwarded-proto", "https"),
                        new Header("x-forwarded-host", "hooks.example.test"),
                        new Header("x-forwarded-by", "203.0.113.1"));
    }

    // Spring Boot's own way

    /**
     * Where Spring Boot finds a cloud platform, it has the server read these headers. The server
     * believes them from every private address, and it rewrites them in the request: a webhook
     * would be stored without {@code X-Forwarded-By} and with another {@code X-Forwarded-For}.
     * Postfly turns that off.
     */
    @Test
    void onACloudPlatformTheHeadersAreLeftAloneToo() throws Exception {
        data.source("orders");
        Map<String, Object> settings = SecondPostfly.settings(database);
        settings.put("spring.main.cloud-platform", "kubernetes");

        try (ConfigurableApplicationContext onKubernetes =
                new SpringApplicationBuilder(PostflyApplication.class).properties(settings).run()) {
            URI base = baseOf(onKubernetes);

            HttpResponse<String> first = send(get(base, "/api/auth/session", "https"));
            HttpResponse<String> answer = send(webhook(base, "orders"));

            assertThat(cookies(first))
                    .as("this machine is no proxy of that Postfly")
                    .singleElement()
                    .asString()
                    .matches(TOKEN + "SameSite=Lax");
            assertThat(answer.statusCode()).isEqualTo(200);
            assertThat(forwardedHeadersOfTheOnlyEvent())
                    .containsExactlyInAnyOrder(
                            new Header("x-forwarded-for", CLIENT),
                            new Header("x-forwarded-proto", "https"),
                            new Header("x-forwarded-host", "hooks.example.test"),
                            new Header("x-forwarded-by", "203.0.113.1"));
        }
    }

    // A list that cannot be used

    /** What the owner of the instance sees in the log, in place of a stack trace. */
    @Test
    void startWithAListThatCannotBeUsedStopsAndSaysWhy(CapturedOutput output) {
        Map<String, Object> settings = SecondPostfly.settings(database);
        settings.put("POSTFLY_TRUSTED_PROXIES", "127.0.0.1,caddy");

        assertThatThrownBy(() ->
                        new SpringApplicationBuilder(PostflyApplication.class)
                                .properties(settings)
                                .run()
                                .close())
                .rootCause()
                .isInstanceOf(InvalidTrustedProxiesException.class);

        assertThat(output.getOut())
                .contains("APPLICATION FAILED TO START")
                .contains(
                        "Description:\n\nPOSTFLY_TRUSTED_PROXIES has an entry that cannot be used:"
                                + " \"caddy\".")
                .contains("Action:\n\nSet POSTFLY_TRUSTED_PROXIES to the addresses of the reverse")
                .contains("A host name cannot be used")
                .doesNotContain("InvalidTrustedProxiesException");
    }

    // Helpers

    private static URI baseOf(ConfigurableApplicationContext postfly) {
        String itsPort = postfly.getEnvironment().getRequiredProperty("local.server.port");
        return URI.create("http://127.0.0.1:" + itsPort);
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** A request as a proxy passes it on, for a client that reached the proxy this way. */
    private static HttpRequest get(URI base, String path, String protocol) {
        return HttpRequest.newBuilder(base.resolve(path))
                .header("X-Forwarded-For", CLIENT)
                .header("X-Forwarded-Proto", protocol)
                .build();
    }

    private HttpRequest login(URI base, String token, String protocol) {
        String body = json.writeValueAsString(new EmailAndPassword(EMAIL, PASSWORD));
        return HttpRequest.newBuilder(base.resolve("/api/auth/login"))
                .header("X-Forwarded-For", CLIENT)
                .header("X-Forwarded-Proto", protocol)
                .header("Content-Type", "application/json")
                .header("Cookie", "XSRF-TOKEN=" + token)
                .header("X-XSRF-TOKEN", token)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    private static HttpRequest webhook(URI base, String slug) {
        return HttpRequest.newBuilder(base.resolve("/in/" + slug))
                .header("X-Forwarded-For", CLIENT)
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", "hooks.example.test")
                .header("X-Forwarded-By", "203.0.113.1")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"id\": 1}"))
                .build();
    }

    private static List<String> cookies(HttpResponse<String> response) {
        return response.headers().allValues("set-cookie");
    }

    private static String tokenOf(HttpResponse<String> response) {
        return valueOf(response, "XSRF-TOKEN");
    }

    /** The value that the answer sets for the cookie with this name. */
    private static String valueOf(HttpResponse<String> response, String name) {
        return cookies(response).stream()
                .filter(header -> header.startsWith(name + "="))
                .map(header -> header.substring(name.length() + 1, header.indexOf(';')))
                .findFirst()
                .orElseThrow();
    }

    /** With names in lower case, because the client of these tests may send them in any case. */
    private List<Header> forwardedHeadersOfTheOnlyEvent() {
        assertThat(events.count()).isEqualTo(1);
        return events.findAll().getFirst().getHeaders().stream()
                .map(header -> new Header(header.name().toLowerCase(Locale.ROOT), header.value()))
                .filter(header -> header.name().startsWith("x-forwarded-"))
                .toList();
    }
}
