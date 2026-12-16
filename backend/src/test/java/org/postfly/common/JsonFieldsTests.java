package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class JsonFieldsTests {

    private static final Set<String> TAKEN = Set.of("name", "enabled", "options", "secret");

    private final JsonMapper json = JsonMapper.shared();

    // The body

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "[{\"name\": \"a\"}]", "\"name\"", "5", "true"})
    void bodyThatIsNoObjectIsRefusedAsABodyThatCannotBeRead(String body) {
        ApiException refused =
                catchThrowableOfType(
                        ApiException.class, () -> JsonFields.of(json.readTree(body), TAKEN));

        assertThat(refused.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(refused.code()).isEqualTo("invalid_body");
        assertThat(refused).hasMessage("The request body must be a JSON object.");
    }

    @Test
    void missingBodyIsRefusedTheSameWay() {
        assertThatThrownBy(() -> JsonFields.of(null, TAKEN))
                .isInstanceOf(ApiException.class)
                .hasMessage("The request body must be a JSON object.");
    }

    @Test
    void objectWithoutFieldsIsTaken() {
        JsonFields fields = fields("{}");

        assertThat(fields.names()).isEmpty();
        assertThat(fields.has("name")).isFalse();
    }

    // Fields that the URL does not take

    @ParameterizedTest
    @ValueSource(strings = {"enable", "Name", "NAME", "id", "a.b-c_d", "x"})
    void fieldThatTheUrlDoesNotTakeIsRefusedByItsName(String name) {
        JsonNode body = json.createObjectNode().put("name", "a").put(name, true);

        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> JsonFields.of(body, TAKEN));

        assertThat(refused)
                .hasMessage(
                        "The request has a field that this URL does not take. It takes: enabled,"
                                + " name, options, secret.");
        assertThat(refused.field()).isEqualTo(name);
    }

    /** The name comes from the request, so only a short and plain one is repeated. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "name ",
                "two words",
                "line\nbreak",
                "quote\"",
                "<b>",
                "näme",
                "a/b"
            })
    void fieldWithANameThatIsNotPlainIsRefusedWithoutItsName(String name) {
        JsonNode body = json.createObjectNode().put(name, true);

        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> JsonFields.of(body, TAKEN));

        assertThat(refused.field()).isNull();
        assertThat(refused)
                .hasMessage(
                        "The request has a field that this URL does not take. It takes: enabled,"
                                + " name, options, secret.");
    }

    @Test
    void fieldWithALongNameIsRefusedWithoutItsName() {
        String longest = "x".repeat(64);
        JsonNode shown = json.createObjectNode().put(longest, 1);
        JsonNode hidden = json.createObjectNode().put(longest + "x", 1);

        assertThat(
                        catchThrowableOfType(
                                        InvalidInputException.class,
                                        () -> JsonFields.of(shown, TAKEN))
                                .field())
                .isEqualTo(longest);
        assertThat(
                        catchThrowableOfType(
                                        InvalidInputException.class,
                                        () -> JsonFields.of(hidden, TAKEN))
                                .field())
                .isNull();
    }

    @Test
    void urlThatTakesNothingRefusesEveryField() {
        assertThatThrownBy(() -> JsonFields.of(json.readTree("{\"name\": 1}"), Set.of()))
                .isInstanceOf(InvalidInputException.class);
        assertThat(JsonFields.of(json.readTree("{}"), Set.of()).names()).isEmpty();
    }

    // Left out, or sent as null

    @Test
    void fieldThatWasSentAsNullWasNamedAndOneThatWasLeftOutWasNot() {
        JsonFields fields = fields("{\"name\": null, \"enabled\": false}");

        assertThat(fields.has("name")).isTrue();
        assertThat(fields.has("enabled")).isTrue();
        assertThat(fields.has("secret")).isFalse();
        assertThat(fields.names()).containsExactly("enabled", "name");
    }

    @Test
    void valueOfAFieldThatWasLeftOutOrSentAsNullIsNull() {
        JsonFields fields =
                fields("{\"name\": null, \"enabled\": null, \"options\": null, \"secret\": null}");

        assertThat(fields.text("name")).isNull();
        assertThat(fields.truth("enabled")).isNull();
        assertThat(fields.object("options")).isNull();
        assertThat(fields("{}").text("name")).isNull();
        assertThat(fields("{}").truth("enabled")).isNull();
        assertThat(fields("{}").object("options")).isNull();
    }

    @Test
    void withoutNullsAFieldThatWasSentAsNullCountsAsLeftOut() {
        JsonFields sent = fields("{\"name\": null, \"enabled\": false, \"secret\": \"\"}");

        JsonFields fields = sent.withoutNulls();

        assertThat(fields.has("name")).isFalse();
        assertThat(fields.names()).containsExactly("enabled", "secret");
        assertThat(fields.truth("enabled")).isFalse();
        assertThat(fields.text("secret")).isEmpty();
        assertThat(sent.has("name")).as("what was sent stays as it is").isTrue();
    }

    // Values

    @Test
    void textIsReadAsItWasSent() {
        assertThat(fields("{\"name\": \"  a b\\n\"}").text("name")).isEqualTo("  a b\n");
        assertThat(fields("{\"name\": \"\"}").text("name")).isEmpty();
    }

    /** Nothing is turned into text: {@code 5} is not {@code "5"}. */
    @ParameterizedTest
    @ValueSource(strings = {"5", "1.5", "true", "false", "{}", "[]", "[\"a\"]", "{\"a\": \"b\"}"})
    void valueThatIsNotTextIsRefusedWhereTextIsWanted(String value) {
        JsonFields fields = fields("{\"name\": %s}".formatted(value));

        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> fields.text("name"));

        assertThat(refused).hasMessage("The value of name must be text.");
        assertThat(refused.field()).isEqualTo("name");
    }

    @Test
    void trueAndFalseAreRead() {
        assertThat(fields("{\"enabled\": true}").truth("enabled")).isTrue();
        assertThat(fields("{\"enabled\": false}").truth("enabled")).isFalse();
    }

    /** Nothing is turned into true or false: neither {@code "true"} nor {@code 1}. */
    @ParameterizedTest
    @ValueSource(strings = {"\"true\"", "\"false\"", "1", "0", "\"\"", "{}", "[]", "[true]"})
    void valueThatIsNeitherTrueNorFalseIsRefusedWhereOneOfThemIsWanted(String value) {
        JsonFields fields = fields("{\"enabled\": %s}".formatted(value));

        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> fields.truth("enabled"));

        assertThat(refused).hasMessage("The value of enabled must be true or false.");
        assertThat(refused.field()).isEqualTo("enabled");
    }

    @Test
    void objectIsReadAsItWasSent() {
        JsonFields fields = fields("{\"options\": {\"a\": [1, {\"b\": null}]}}");

        assertThat(fields.object("options"))
                .isEqualTo(json.readTree("{\"a\": [1, {\"b\": null}]}"));
        assertThat(fields("{\"options\": {}}").object("options").isEmpty()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[{}]", "\"{}\"", "5", "true"})
    void valueThatIsNoObjectIsRefusedWhereAnObjectIsWanted(String value) {
        JsonFields fields = fields("{\"options\": %s}".formatted(value));

        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> fields.object("options"));

        assertThat(refused).hasMessage("The value of options must be a JSON object.");
        assertThat(refused.field()).isEqualTo("options");
    }

    /** A value can be a secret, and what is printed can end up in a log. */
    @Test
    void textOfTheFieldsShowsTheirNamesAndNotTheirValues() {
        JsonFields fields = fields("{\"secret\": \"whsec_do_not_print\", \"name\": \"billing\"}");

        assertThat(fields).hasToString("JsonFields[name, secret]");
    }

    private JsonFields fields(String body) {
        return JsonFields.of(json.readTree(body), TAKEN);
    }
}
