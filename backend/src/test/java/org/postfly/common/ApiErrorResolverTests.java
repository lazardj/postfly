package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class ApiErrorResolverTests {

    private static final String SECRET = "s3cret-that-must-stay-out";

    private final JsonMapper json = JsonMapper.builder().build();
    private final ApiErrorResolver resolver = new ApiErrorResolver(new ApiErrorWriter(json));

    @ParameterizedTest
    @ValueSource(
            strings = {"/", "/events", "/in/some-slug", "/apiary", "/actuator/health", "/error"})
    void failureOutsideTheApiIsLeftToOthers(String path) {
        MockHttpServletResponse response = new MockHttpServletResponse();

        ModelAndView handled =
                resolver.resolveException(
                        request("GET", path), response, null, new IllegalStateException("no"));

        assertThat(handled).isNull();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsByteArray()).isEmpty();
        assertThat(response.getHeaderNames()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api", "/api/", "/api/sources", "/api/a/b/c", "/%61pi/sources"})
    void failureInsideTheApiIsAnsweredHere(String path) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        ModelAndView handled =
                resolver.resolveException(
                        request("GET", path),
                        response,
                        null,
                        new InvalidInputException("name", "Enter a name."));

        assertThat(handled).isNotNull();
        assertThat(handled.isEmpty()).as("nothing is left to render").isTrue();
        assertThat(response.getStatus()).isEqualTo(400);
    }

    @Test
    void answerIsJsonOfTheOneFormAndSaysHowLongItIs() throws Exception {
        MockHttpServletResponse response = answerTo(new InvalidInputException("url", "Enter it."));

        assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_JSON_VALUE);
        assertThat(response.getContentLength()).isEqualTo(response.getContentAsByteArray().length);
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"invalid_input\",\"message\":\"Enter it.\","
                                + "\"details\":{\"field\":\"url\"}}}");
    }

    @Test
    void inputThatIsWrongAsAWholeNamesNoField() throws Exception {
        MockHttpServletResponse response =
                answerTo(new InvalidInputException(null, "These two do not fit together."));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"invalid_input\",\"message\":\"These two do not fit"
                                + " together.\",\"details\":{}}}");
    }

    @Test
    void refusalOfTheApiKeepsItsStatusCodeMessageAndDetails(CapturedOutput output)
            throws Exception {
        MockHttpServletResponse response =
                answerTo(
                        new ApiException(
                                HttpStatus.CONFLICT,
                                "source_in_use",
                                "Two connections use this source.",
                                Map.of("connections", 2)));

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"source_in_use\","
                                + "\"message\":\"Two connections use this source.\","
                                + "\"details\":{\"connections\":2}}}");
        assertThat(output.getAll()).as("a refusal is no fault, so nothing is logged").isEmpty();
    }

    /** For an answer that says when to ask again, for one. */
    @Test
    void refusalOfTheApiCanAddHeadersToItsAnswer() throws Exception {
        MockHttpServletResponse response =
                answerTo(
                        new ApiException(
                                HttpStatus.TOO_MANY_REQUESTS,
                                "too_many",
                                "Try again later.",
                                Map.of("retryAfterSeconds", 90),
                                Map.of("Retry-After", "90")));

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeaders("Retry-After")).containsExactly("90");
        assertThat(response.getContentType()).isEqualTo("application/json");
        assertThat(errorOf(response).at("/details/retryAfterSeconds").asInt()).isEqualTo(90);
    }

    @Test
    void refusalOfTheApiAddsNoHeaderUnlessItNamesOne() {
        MockHttpServletResponse response =
                answerTo(new ApiException(HttpStatus.CONFLICT, "source_in_use", "In use."));

        assertThat(response.getHeaderNames())
                .containsExactlyInAnyOrder("Content-Type", "Content-Length");
    }

    /** Jackson's words repeat a part of the body, which can be a part of a password. */
    @Test
    void bodyThatCannotBeReadIsNotRepeated(CapturedOutput output) throws Exception {
        MockHttpServletResponse response =
                answerTo(
                        new HttpMessageNotReadableException(
                                "JSON parse error: Unrecognized token '" + SECRET + "'",
                                new IllegalArgumentException(SECRET),
                                new MockHttpInputMessage(SECRET.getBytes())));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(errorOf(response).get("code").asString()).isEqualTo("invalid_body");
        assertThat(errorOf(response).get("message").asString())
                .isEqualTo(
                        "The request body is missing, or it is not JSON of the form that this URL"
                                + " takes.");
        assertThat(response.getContentAsString()).doesNotContain(SECRET);
        assertThat(output.getAll()).isEmpty();
    }

    // A body with a field that its class does not have

    record Named(String name) {}

    record EmailAndPassword(String email, String password) {}

    /** In the words that a body which is read field by field is answered in. */
    @Test
    void fieldThatTheClassOfABodyDoesNotHaveIsNamedWithTheOnesThatItHas(CapturedOutput output)
            throws Exception {
        MockHttpServletResponse response =
                answerTo(
                        unreadable(
                                "{\"name\": \"ci\", \"expiresAt\": \"%s\"}".formatted(SECRET),
                                Named.class));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(json.readTree(response.getContentAsString()))
                .isEqualTo(
                        json.readTree(
                                """
                                {"error": {
                                  "code": "invalid_input",
                                  "message": "The request has a field that this URL does not take. \
                                It takes: name.",
                                  "details": {"field": "expiresAt"}
                                }}
                                """));
        assertThat(response.getContentAsString()).doesNotContain(SECRET);
        assertThat(output.getAll()).isEmpty();
    }

    @Test
    void namesThatTheClassHasAreSaidInTheOrderOfTheAlphabet() throws Exception {
        MockHttpServletResponse response =
                answerTo(
                        unreadable(
                                "{\"password\": \"%s\", \"role\": \"admin\"}".formatted(SECRET),
                                EmailAndPassword.class));

        assertThat(errorOf(response).get("message").asString())
                .isEqualTo(
                        "The request has a field that this URL does not take. It takes: email,"
                                + " password.");
        assertThat(errorOf(response).get("details").get("field").asString()).isEqualTo("role");
        assertThat(response.getContentAsString()).doesNotContain(SECRET);
    }

    /** A request can call a field anything. Only a plain name is said back. */
    @ParameterizedTest
    @ValueSource(strings = {"<b>", "a name", "", "s3cret-that-must-stay-out/"})
    void nameOfAFieldThatIsNotPlainIsNotRepeated(String field) throws Exception {
        MockHttpServletResponse response =
                answerTo(unreadable("{\"%s\": 1}".formatted(field), Named.class));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(errorOf(response).get("code").asString()).isEqualTo("invalid_input");
        assertThat(errorOf(response).get("details").isEmpty()).isTrue();
        assertThat(response.getContentAsString()).doesNotContain(field.isEmpty() ? "<" : field);
    }

    /** Whatever else Jackson has against a body: its words stay out of the answer. */
    @ParameterizedTest
    @ValueSource(strings = {"{\"name\": 5}", "{\"name\": [\"s3cret-that-must-stay-out\"]}", "[]"})
    void otherThingsThatJacksonRefusesAreABodyThatCannotBeRead(String body) throws Exception {
        MockHttpServletResponse response = answerTo(unreadable(body, Named.class));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(errorOf(response).get("code").asString()).isEqualTo("invalid_body");
        assertThat(errorOf(response).get("details").isEmpty()).isTrue();
        assertThat(response.getContentAsString()).doesNotContain(SECRET);
    }

    /** Jackson can leave out which fields there are. Then there is nothing to name them by. */
    @Test
    void fieldOfAClassWhoseFieldsJacksonDoesNotNameIsABodyThatCannotBeRead() throws Exception {
        UnrecognizedPropertyException unknown =
                UnrecognizedPropertyException.from(
                        JsonMapper.shared().createParser("{}"), Named.class, "expiresAt", null);

        MockHttpServletResponse response =
                answerTo(
                        new HttpMessageNotReadableException(
                                "JSON parse error",
                                unknown,
                                new MockHttpInputMessage(new byte[0])));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(errorOf(response).get("code").asString()).isEqualTo("invalid_body");
    }

    @Test
    void urlWithNothingBehindItIsNotFound() throws Exception {
        MockHttpServletResponse response =
                answerTo(new NoResourceFoundException(HttpMethod.GET, "/api/" + SECRET, SECRET));

        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"not_found\","
                                + "\"message\":\"The API has nothing at this URL.\","
                                + "\"details\":{}}}");
    }

    /** An id that can be no id is the id of nothing. What was sent is not repeated. */
    @Test
    void idInThePathThatIsNoIdNamesNothing(CapturedOutput output) throws Exception {
        MockHttpServletResponse response = answerTo(mismatch(0, "id", UUID.class));

        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"not_found\","
                                + "\"message\":\"The API has nothing at this URL.\","
                                + "\"details\":{}}}");
        assertThat(output.getAll()).isEmpty();
    }

    @Test
    void valueInTheQueryOfTheWrongKindIsInputThatCannotBeUsed(CapturedOutput output)
            throws Exception {
        MockHttpServletResponse response = answerTo(mismatch(1, "limit", int.class));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"invalid_input\","
                                + "\"message\":\"The value of limit cannot be used.\","
                                + "\"details\":{\"field\":\"limit\"}}}");
        assertThat(output.getAll()).isEmpty();
    }

    @Test
    void methodThatAUrlDoesNotTakeIsAnsweredWithTheOnesItTakes() throws Exception {
        MockHttpServletResponse response =
                answerTo(new HttpRequestMethodNotSupportedException("GET", List.of("POST")));

        assertThat(response.getStatus()).isEqualTo(405);
        assertThat(response.getHeader(HttpHeaders.ALLOW)).isEqualTo("POST");
        assertThat(errorOf(response).get("code").asString()).isEqualTo("method_not_allowed");
        assertThat(errorOf(response).get("message").asString())
                .isEqualTo("This URL does not take requests with this method.");
    }

    @Test
    void bodyThatIsNotJsonIsAnUnsupportedMediaType() throws Exception {
        MockHttpServletResponse response =
                answerTo(
                        new HttpMediaTypeNotSupportedException(
                                MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON)));

        assertThat(response.getStatus()).isEqualTo(415);
        assertThat(errorOf(response).get("code").asString()).isEqualTo("unsupported_media_type");
        assertThat(errorOf(response).get("message").asString())
                .isEqualTo(
                        "Send the body as JSON, with the header Content-Type: application/json.");
    }

    @Test
    void requestForAnythingButJsonIsNotAcceptable() throws Exception {
        MockHttpServletResponse response =
                answerTo(
                        new HttpMediaTypeNotAcceptableException(
                                List.of(MediaType.APPLICATION_JSON)));

        assertThat(response.getStatus()).isEqualTo(406);
        assertThat(errorOf(response).get("code").asString()).isEqualTo("not_acceptable");
        assertThat(errorOf(response).get("message").asString())
                .isEqualTo("The API answers with JSON. Ask for application/json, or for anything.");
    }

    @Test
    void otherMistakeThatSpringFindsIsNamedAfterItsStatusAndNotRepeated(CapturedOutput output)
            throws Exception {
        MockHttpServletResponse response =
                answerTo(new MissingServletRequestParameterException(SECRET, "String"));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"bad_request\","
                                + "\"message\":\"The request cannot be used as it is.\","
                                + "\"details\":{}}}");
        assertThat(output.getAll()).isEmpty();
    }

    @Test
    void reasonOfAStatusThatSomeCodeThrewIsNotRepeated() throws Exception {
        MockHttpServletResponse response =
                answerTo(new ResponseStatusException(HttpStatus.GONE, SECRET));

        assertThat(response.getStatus()).isEqualTo(410);
        assertThat(errorOf(response).get("code").asString()).isEqualTo("gone");
        assertThat(response.getContentAsString()).doesNotContain(SECRET);
    }

    @Test
    void faultIsAnsweredWithoutItsWordsAndLoggedWithThem(CapturedOutput output) throws Exception {
        MockHttpServletResponse response =
                answerTo(
                        request("POST", "/api/sources"),
                        new IllegalStateException("the words of the fault"));

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"internal_error\",\"message\":\"Postfly could not do"
                                + " this, because of a fault of its own. Its log says more.\","
                                + "\"details\":{}}}");
        assertThat(output.getAll())
                .contains("ERROR")
                .contains("POST /api/sources failed, by a fault in Postfly")
                .contains("java.lang.IllegalStateException: the words of the fault")
                .contains("at org.postfly.common.ApiErrorResolverTests");
    }

    /** The text of a database error can hold the values of a row. */
    @Test
    void faultOfTheDatabaseIsLoggedByItsKindOnly(CapturedOutput output) throws Exception {
        SQLException refused =
                new SQLException("Key (email)=(" + SECRET + ") already exists.", "23505");

        MockHttpServletResponse response =
                answerTo(
                        request("POST", "/api/sources"),
                        new DataIntegrityViolationException("could not insert " + SECRET, refused));

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(errorOf(response).get("code").asString()).isEqualTo("internal_error");
        assertThat(response.getContentAsString()).doesNotContain(SECRET);
        assertThat(output.getAll())
                .contains("ERROR")
                .contains(
                        "POST /api/sources failed. The database failed:"
                                + " DataIntegrityViolationException, SQL state 23505")
                .doesNotContain(SECRET)
                .doesNotContain("\tat ");
    }

    @Test
    void serverErrorThatSpringFindsIsAFaultToo(CapturedOutput output) throws Exception {
        MockHttpServletResponse response =
                answerTo(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "the reason"));

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(errorOf(response).get("code").asString()).isEqualTo("internal_error");
        assertThat(response.getContentAsString()).doesNotContain("the reason");
        assertThat(output.getAll()).contains("ERROR", "failed, by a fault in Postfly");
    }

    @Test
    void timeoutOfSpringIsAFaultToo(CapturedOutput output) throws Exception {
        MockHttpServletResponse response = answerTo(new AsyncRequestTimeoutException());

        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(output.getAll()).contains("ERROR");
    }

    /** A URI is logged as it was sent. Decoded, it could start a line of its own in the log. */
    @Test
    void uriCannotAddALineToTheLog(CapturedOutput output) {
        MockHttpServletRequest request = request("GET", "/api/x%0AERROR%20forged%20line");

        resolver.resolveException(
                request, new MockHttpServletResponse(), null, new IllegalStateException("no"));

        assertThat(output.getAll())
                .contains("GET /api/x%0AERROR%20forged%20line failed")
                .doesNotContain("\nERROR forged line");
    }

    @Test
    void callerThatHungUpIsNotAnsweredAndNotLogged(CapturedOutput output) {
        MockHttpServletResponse response = new MockHttpServletResponse();

        ModelAndView handled =
                resolver.resolveException(
                        request("GET", "/api/events"),
                        response,
                        null,
                        new AsyncRequestNotUsableException("gone", new IOException("Broken pipe")));

        assertThat(handled).isNotNull();
        assertThat(response.getContentAsByteArray()).isEmpty();
        assertThat(output.getAll()).isEmpty();
    }

    /** For example a download that fails halfway: the status and a part of the body are out. */
    @Test
    void answerThatIsAlreadyOnItsWayIsLeftAsItIsAndTheFaultIsLogged(CapturedOutput output)
            throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(HttpServletResponse.SC_OK);
        response.getOutputStream().write("the first half".getBytes());
        response.flushBuffer();

        ModelAndView handled =
                resolver.resolveException(
                        request("GET", "/api/events/1/body"),
                        response,
                        null,
                        new IllegalStateException("no"));

        assertThat(handled).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString()).isEqualTo("the first half");
        assertThat(output.getAll()).contains("GET /api/events/1/body failed");
    }

    /** What a controller wrote before it failed must not come before the error. */
    @Test
    void whatWasWrittenButNotSentIsDroppedBeforeTheErrorIsWritten() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.getOutputStream().write("{\"half\":".getBytes());

        resolver.resolveException(
                request("GET", "/api/events"),
                response,
                null,
                new InvalidInputException("from", "Enter a date."));

        assertThat(response.getContentAsString()).startsWith("{\"error\":{");
    }

    private MockHttpServletResponse answerTo(Exception exception) {
        return answerTo(request("GET", "/api/sources"), exception);
    }

    private MockHttpServletResponse answerTo(MockHttpServletRequest request, Exception exception) {
        MockHttpServletResponse response = new MockHttpServletResponse();
        ModelAndView handled = resolver.resolveException(request, response, null, exception);
        assertThat(handled).as("the failure is answered here").isNotNull();
        return response;
    }

    /** What Spring makes of a body that Jackson does not read into the class of a handler. */
    private static HttpMessageNotReadableException unreadable(String body, Class<?> into) {
        JsonMapper.Builder builder = JsonMapper.builder();
        JsonConfig config = new JsonConfig();
        config.textIsNotMadeOfOtherValues().customize(builder);
        config.fieldThatAClassDoesNotHaveIsRefused().customize(builder);
        try {
            builder.build().readValue(body, into);
        } catch (JacksonException refused) {
            return new HttpMessageNotReadableException(
                    "JSON parse error: " + refused.getOriginalMessage(),
                    refused,
                    new MockHttpInputMessage(body.getBytes(StandardCharsets.UTF_8)));
        }
        throw new AssertionError("Jackson read the body: " + body);
    }

    private JsonNode errorOf(MockHttpServletResponse response) throws Exception {
        JsonNode body = json.readTree(response.getContentAsString());
        assertThat(body.propertyNames()).containsExactly("error");
        assertThat(body.get("error").propertyNames()).containsExactly("code", "message", "details");
        return body.get("error");
    }

    private static MockHttpServletRequest request(String method, String uri) {
        return new MockHttpServletRequest(method, uri);
    }

    /** A method of the kind that takes an id in the path and a number in the query. */
    @SuppressWarnings("unused")
    private static void handler(@PathVariable UUID id, @RequestParam int limit) {}

    /** What Spring throws when the value for a parameter of that method is of the wrong kind. */
    private static MethodArgumentTypeMismatchException mismatch(
            int parameter, String name, Class<?> type) throws Exception {
        Method handler =
                ApiErrorResolverTests.class.getDeclaredMethod("handler", UUID.class, int.class);
        return new MethodArgumentTypeMismatchException(
                SECRET,
                type,
                name,
                new MethodParameter(handler, parameter),
                new IllegalArgumentException(SECRET));
    }
}
