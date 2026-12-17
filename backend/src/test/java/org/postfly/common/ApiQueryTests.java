package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.ApiAnswers.assertRefused;

import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.util.Collections;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.RawHttp;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * What the API makes of a query string that cannot be read, and of a body that is a form.
 *
 * <p>Most of these tests go through the real HTTP server, because that is where the difference was:
 * the server fails on such a query string when it is asked for a parameter, and it reads a form as
 * parameters. Neither happens to a request that a test builds for {@code MockMvc}.
 */
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class ApiQueryTests {

    private static final String UNREADABLE =
            "{\"error\":{\"code\":\"invalid_input\",\"message\":\"The query string of the request"
                    + " cannot be read. Write its names and values as UTF-8, with a % and two hex"
                    + " digits for a byte that a URL cannot have.\",\"details\":{}}}";

    private static final String SEARCHED_FOR = "sk_live_Hq7pZr2mWx9c";

    @LocalServerPort private int port;

    @Autowired private MockMvcTester mvc;

    @Autowired private TestData data;

    @BeforeEach
    @AfterEach
    void emptyTheInstance() {
        data.deleteEverything();
    }

    // A query string that cannot be read

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/api/auth/session?a=%zz",
                "/api/auth/session?a=%",
                "/api/auth/session?%zz=1",
                "/api/auth/session?=5",
                "/api/auth/session?a=%ff",
                "/api/auth/session?a=%c3%28",
                "/api/auth/session?a=%ed%a0%80",
                // Before anyone asks who sent the request: the answer says nothing of the API.
                "/api/events?q=%zz",
                "/api/stats?=5",
                "/api/sources/0193a6b2-7c1e-7000-8000-000000000001?a=%zz",
                "/api/openapi.json?a=%zz",
                "/api/nothing-is-here?a=%zz",
            })
    void queryStringThatCannotBeReadIsAnsweredWith400InTheFormOfTheApi(String uri)
            throws IOException {
        RawHttp.Response response = get(uri);

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.header("Content-Type")).isEqualTo("application/json");
        assertThat(response.text()).endsWith("\r\n\r\n" + UNREADABLE);
    }

    /** The CSRF check asks for a parameter of a request that has no token in its header. */
    @ParameterizedTest
    @ValueSource(strings = {"POST", "PATCH", "DELETE"})
    void requestThatChangesSomethingIsAnsweredTheSameWay(String method) throws IOException {
        RawHttp.Response response = send(method, "/api/auth/login?a=%zz", "", "");

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.text()).endsWith("\r\n\r\n" + UNREADABLE);
    }

    @Test
    void signedInRequestIsAnsweredTheSameWay() {
        Cookie session = TestAdmin.setUp(mvc);

        MvcTestResult result =
                TestAdmin.signedIn(mvc.get().uri("/api/events"), session)
                        .with(request -> {
                            request.setQueryString("limit=5&q=" + SEARCHED_FOR + "%zz");
                            return request;
                        })
                        .exchange();

        assertRefused(result, null, QueryString.UNREADABLE_MESSAGE);
    }

    /**
     * The words of the server's own failure had the parameter and its value in them, and they went
     * to the log with the fault that the failure was taken for.
     */
    @Test
    void whatSomeoneSearchedForIsNotInTheLogAndNoFaultIsLogged(CapturedOutput output)
            throws IOException {
        Cookie session = TestAdmin.setUp(mvc);

        RawHttp.Response response =
                send(
                        "GET",
                        "/api/events?q=" + SEARCHED_FOR + "%zz",
                        "Cookie: postfly_session=%s\r\n".formatted(session.getValue()),
                        "");

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.text()).doesNotContain(SEARCHED_FOR);
        assertThat(output.getAll())
                .doesNotContain(SEARCHED_FOR)
                .doesNotContain("InvalidParameterException")
                .doesNotContain("failed, by a fault in Postfly");
    }

    /**
     * The server counts the parameters of a request and fails at 1,000, when a handler asks for
     * them.
     */
    @Test
    void moreParametersThanTheServerCountsAreNoFault() throws IOException {
        Cookie session = TestAdmin.setUp(mvc);
        String many = String.join("&", Collections.nCopies(1100, "a=1"));

        RawHttp.Response response =
                send(
                        "GET",
                        "/api/events?" + many,
                        "Cookie: postfly_session=%s\r\n".formatted(session.getValue()),
                        "");

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.text())
                .contains("The request has a parameter that this URL does not take.");
    }

    @Test
    void queryStringThatCanBeReadIsReadAsBefore() throws IOException {
        Cookie session = TestAdmin.setUp(mvc);
        String cookie = "Cookie: postfly_session=%s\r\n".formatted(session.getValue());

        assertThat(send("GET", "/api/events?limit=5&q=a+b%21&", cookie, "").status())
                .isEqualTo(200);
        assertThat(send("GET", "/api/events?limit=5&limit=6", cookie, "").text())
                .contains("The request can have limit once.");
        assertThat(send("GET", "/api/events?q", cookie, "").text())
                .contains("The value of q cannot be empty.");
        assertThat(send("GET", "/api/events?n%C3%A4me=1", cookie, "").text())
                .contains("The request has a parameter that this URL does not take.");
        assertThat(send("GET", "/api/events?", cookie, "").status()).isEqualTo(200);
    }

    // A body that is a form

    /**
     * The server would read such a body as parameters when the CSRF check asks for one, and fail on
     * one that it cannot read. Nothing reads it now, and the request is refused for what it lacks.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "email=a%40b.test&password=a-long-password-1",
                "email=%zz&=5",
                "_csrf=" + TestAdmin.CSRF_TOKEN,
            })
    void formWithoutACsrfTokenInTheHeaderIsRefusedForTheToken(String form) throws IOException {
        RawHttp.Response response =
                send(
                        "POST",
                        "/api/auth/login",
                        "Content-Type: application/x-www-form-urlencoded\r\n"
                                + "Cookie: XSRF-TOKEN=%s\r\n".formatted(TestAdmin.CSRF_TOKEN),
                        form);

        assertThat(response.status()).isEqualTo(403);
        assertThat(response.header("Content-Type")).isEqualTo("application/json");
        assertThat(response.text()).contains("\"code\":\"csrf_token_invalid\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"email=a%40b.test&password=a-long-password-1", "email=%zz&=5"})
    void formWithItsCsrfTokenIsRefusedAsABodyThatIsNoJson(String form) throws IOException {
        RawHttp.Response response =
                send(
                        "POST",
                        "/api/auth/login",
                        "Content-Type: application/x-www-form-urlencoded\r\n"
                                + "Cookie: XSRF-TOKEN=%s\r\n".formatted(TestAdmin.CSRF_TOKEN)
                                + "X-XSRF-TOKEN: %s\r\n".formatted(TestAdmin.CSRF_TOKEN),
                        form);

        assertThat(response.status()).isEqualTo(415);
        assertThat(response.header("Content-Type")).isEqualTo("application/json");
        assertThat(response.text()).contains("\"code\":\"unsupported_media_type\"");
    }

    private RawHttp.Response get(String uri) throws IOException {
        return send("GET", uri, "", "");
    }

    /**
     * @param headers the other headers of the request, each with its line break
     */
    private RawHttp.Response send(String method, String uri, String headers, String body)
            throws IOException {
        return RawHttp.send(
                port,
                RawHttp.bytes(
                        "%s %s HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
                                        .formatted(method, uri)
                                + headers
                                + "Content-Length: %d\r\n\r\n".formatted(body.length())
                                + body));
    }
}
