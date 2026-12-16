package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What the tests of the API read from an answer, and the checks that many of them make. */
public final class ApiAnswers {

    private static final JsonMapper JSON = JsonMapper.shared();

    private ApiAnswers() {}

    public static JsonNode bodyOf(MvcTestResult result) {
        try {
            return JSON.readTree(result.getResponse().getContentAsString());
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    public static String textOf(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    public static String idOf(JsonNode thing) {
        return thing.get("id").asString();
    }

    /** Checks that a request was refused for a value, with exactly this answer. */
    public static void assertRefused(MvcTestResult result, String field, String message) {
        assertThat(result)
                .hasStatus(HttpStatus.BAD_REQUEST)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode expected =
                JSON.createObjectNode()
                        .set(
                                "error",
                                JSON.createObjectNode()
                                        .put("code", "invalid_input")
                                        .put("message", message)
                                        .set(
                                                "details",
                                                field == null
                                                        ? JSON.createObjectNode()
                                                        : JSON.createObjectNode()
                                                                .put("field", field)));
        assertThat(bodyOf(result)).isEqualTo(expected);
    }

    /** Checks that a request was answered with {@code 404} and these words. */
    public static void assertNotFound(MvcTestResult result, String message) {
        assertThat(result)
                .hasStatus(HttpStatus.NOT_FOUND)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode error = bodyOf(result).get("error");
        assertThat(error.get("code").asString()).isEqualTo("not_found");
        assertThat(error.get("message").asString()).isEqualTo(message);
        assertThat(error.get("details").isEmpty()).isTrue();
    }

    /**
     * The HMAC-SHA256 of a body in hex, computed by the JDK alone, so that it does not depend on
     * the code under test.
     */
    public static String hmacSha256(String secret, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new AssertionError(e);
        }
    }

    /** Checks that a request was answered with this error, and with no details. */
    public static void assertError(
            MvcTestResult result, HttpStatus status, String code, String message) {
        assertThat(result)
                .hasStatus(status)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON);
        JsonNode expected =
                JSON.createObjectNode()
                        .set(
                                "error",
                                JSON.createObjectNode()
                                        .put("code", code)
                                        .put("message", message)
                                        .set("details", JSON.createObjectNode()));
        assertThat(bodyOf(result)).isEqualTo(expected);
    }
}
