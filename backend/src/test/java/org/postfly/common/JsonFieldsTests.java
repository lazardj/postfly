package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

    @Test
    void listIsReadAsItWasSent() {
        JsonFields fields = fields("{\"options\": [1, {\"b\": null}, [\"c\"]]}");

        assertThat(fields.list("options")).isEqualTo(json.readTree("[1, {\"b\": null}, [\"c\"]]"));
        assertThat(fields("{\"options\": []}").list("options").isEmpty()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"0\": 1}", "\"[]\"", "5", "true"})
    void valueThatIsNoListIsRefusedWhereAListIsWanted(String value) {
        JsonFields fields = fields("{\"options\": %s}".formatted(value));

        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> fields.list("options"));

        assertThat(refused).hasMessage("The value of options must be a list.");
        assertThat(refused.field()).isEqualTo("options");
    }

    @Test
    void listOfAFieldThatWasLeftOutOrSentAsNullIsNull() {
        assertThat(fields("{}").list("options")).isNull();
        assertThat(fields("{\"options\": null}").list("options")).isNull();
    }

    // Names that a request made up

    @ParameterizedTest
    @ValueSource(strings = {"name", "maxAttempts", "a", "X-Shop_Topic.v2", "0"})
    void plainNameIsOneToRepeat(String name) {
        assertThat(JsonFields.plainName(name)).isEqualTo(name);
        assertThat(JsonFields.plainName("x".repeat(64))).hasSize(64);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "two words", "line\nbreak", "quote\"", "<b>", "näme", "a/b"})
    void nameThatIsNotPlainIsNotOneToRepeat(String name) {
        assertThat(JsonFields.plainName(name)).isNull();
        assertThat(JsonFields.plainName("x".repeat(65))).isNull();
        assertThat(JsonFields.plainName(null)).isNull();
    }

    @ParameterizedTest
    @CsvSource({
        "5, 5",
        "1, 1",
        "100, 100",
        "5.0, 5",
        "5.000, 5",
        "5e0, 5",
        "1e2, 100",
        "0.5e1, 5",
    })
    void wholeNumberIsReadHoweverItIsWritten(String value, int number) {
        JsonFields fields = numbers("{\"count\": %s}".formatted(value));

        assertThat(fields.wholeNumber("count", 1, 100)).isEqualTo(number);
    }

    @Test
    void wholeNumberCanBeNegativeOrZeroWhereTheFieldTakesThat() {
        assertThat(numbers("{\"count\": -3}").wholeNumber("count", -5, 5)).isEqualTo(-3);
        assertThat(numbers("{\"count\": 0}").wholeNumber("count", -5, 5)).isZero();
        assertThat(numbers("{\"count\": -0.0}").wholeNumber("count", -5, 5)).isZero();
        assertThat(numbers("{\"count\": 2147483647}").wholeNumber("count", 0, Integer.MAX_VALUE))
                .isEqualTo(Integer.MAX_VALUE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                // No number
                "\"5\"",
                "\"five\"",
                "true",
                "[5]",
                "{\"value\": 5}",
                // No whole number
                "5.5",
                "0.1",
                "4.999999",
                "1e-1",
                // Smaller or larger than the field takes
                "0",
                "-1",
                "101",
                "1e3",
                // Larger than any whole number that Java counts with
                "2147483648",
                "99999999999999999999999999",
                "1e400",
                "-1e400"
            })
    void valueThatIsNoWholeNumberOfTheFieldIsRefused(String value) {
        JsonFields fields = numbers("{\"count\": %s}".formatted(value));

        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> fields.wholeNumber("count", 1, 100));

        assertThat(refused).hasMessage("The value of count must be a whole number from 1 to 100.");
        assertThat(refused.field()).isEqualTo("count");
    }

    @Test
    void numberOfAFieldThatWasLeftOutOrSentAsNullIsNull() {
        assertThat(numbers("{}").wholeNumber("count", 1, 100)).isNull();
        assertThat(numbers("{\"count\": null}").wholeNumber("count", 1, 100)).isNull();
    }

    @Test
    void largeLimitsAreWrittenWithoutSeparators() {
        JsonFields fields = numbers("{\"count\": 60001}");

        assertThatThrownBy(() -> fields.wholeNumber("count", 100, 60_000))
                .hasMessage("The value of count must be a whole number from 100 to 60000.");
    }

    // Times

    @ParameterizedTest
    @CsvSource({
        "2026-01-31T12:00:00Z,           2026-01-31T12:00:00Z",
        "2026-01-31T13:00:00+01:00,      2026-01-31T12:00:00Z",
        "2026-01-31T06:30:00-05:30,      2026-01-31T12:00:00Z",
        "2026-01-31T12:00:00.123456Z,    2026-01-31T12:00:00.123456Z",
        "0001-01-01T00:00:00Z,           0001-01-01T00:00:00Z",
        "9999-12-31T23:59:59.999999999Z, 9999-12-31T23:59:59.999999999Z",
    })
    void timeIsReadWithItsTimeZone(String sent, String moment) {
        assertThat(times("{\"from\": \"%s\"}".formatted(sent)).time("from"))
                .isEqualTo(Instant.parse(moment));
    }

    /**
     * Nothing is turned into a time, and nothing is guessed: not a number of seconds, not a time
     * without its zone, and not the space that a plus sign becomes in a query string.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "5",
                "1772366400",
                "1.5",
                "true",
                "{}",
                "[]",
                "[\"2026-01-31T12:00:00Z\"]",
                "\"\"",
                "\" \"",
                "\"now\"",
                "\"2026-01-31\"",
                "\"2026-01-31T12:00:00\"",
                "\"2026-01-31T12:00Z\"",
                "\"2026-01-31 12:00:00Z\"",
                "\"2026-01-31T12:00:00 01:00\"",
                "\"2026-01-31T12:00:00Z \"",
                "\" 2026-01-31T12:00:00Z\"",
                "\"2026-02-30T12:00:00Z\"",
                "\"2026-01-31T25:00:00Z\"",
                "\"0000-12-31T23:59:59.999999999Z\"",
                "\"+10000-01-01T00:00:00Z\"",
                "\"-0001-01-01T00:00:00Z\""
            })
    void valueThatIsNoTimeWithItsTimeZoneIsRefusedWhereATimeIsWanted(String value) {
        JsonFields fields = times("{\"from\": %s}".formatted(value));

        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> fields.time("from"));

        assertThat(refused)
                .hasMessage(
                        "The value of from must be a time with its time zone, such as"
                                + " 2026-01-31T12:00:00Z.");
        assertThat(refused.field()).isEqualTo("from");
    }

    @ParameterizedTest
    @ValueSource(strings = {"from", "to"})
    void refusalOfATimeNamesTheFieldThatHasIt(String field) {
        JsonFields fields = times("{\"from\": \"yesterday\", \"to\": \"tomorrow\"}");

        InvalidInputException refused =
                catchThrowableOfType(InvalidInputException.class, () -> fields.time(field));

        assertThat(refused)
                .hasMessage(
                        "The value of %s must be a time with its time zone, such as"
                                        .formatted(field)
                                + " 2026-01-31T12:00:00Z.");
        assertThat(refused.field()).isEqualTo(field);
    }

    @Test
    void timeThatWasLeftOutOrSentAsNullIsNoTime() {
        assertThat(times("{}").time("from")).isNull();
        assertThat(times("{\"from\": null}").time("from")).isNull();
        assertThat(times("{\"to\": \"2026-01-31T12:00:00Z\"}").time("from")).isNull();
    }

    // A URL that can be asked without a body

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "{ }"})
    void requestThatSendsNothingNamesNoFieldWhereABodyCanBeLeftOut(String body) {
        assertThat(JsonFields.ofOptional(json.readTree(body), TAKEN).names()).isEmpty();
        assertThat(JsonFields.ofOptional(null, TAKEN).names()).isEmpty();
        assertThat(JsonFields.ofOptional(null, TAKEN).has("name")).isFalse();
    }

    @Test
    void fieldsOfABodyThatCanBeLeftOutAreReadAsAnyOthers() {
        JsonFields fields =
                JsonFields.ofOptional(json.readTree("{\"name\": \"a\", \"secret\": null}"), TAKEN);

        assertThat(fields.names()).containsExactly("name", "secret");
        assertThat(fields.text("name")).isEqualTo("a");
        assertThatThrownBy(() -> JsonFields.ofOptional(json.readTree("{\"nmae\": \"a\"}"), TAKEN))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage(
                        "The request has a field that this URL does not take. It takes: enabled,"
                                + " name, options, secret.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[{\"name\": \"a\"}]", "\"name\"", "5", "true"})
    void bodyThatIsNoObjectIsRefusedAlsoWhereABodyCanBeLeftOut(String body) {
        ApiException refused =
                catchThrowableOfType(
                        ApiException.class,
                        () -> JsonFields.ofOptional(json.readTree(body), TAKEN));

        assertThat(refused.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(refused.code()).isEqualTo("invalid_body");
        assertThat(refused).hasMessage("The request body must be a JSON object.");
    }

    // A URL that takes no fields

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "{ }"})
    void requestThatSendsNothingIsTakenWhereNoFieldsAreTaken(String body) {
        JsonFields.takesNone(json.readTree(body), "Nothing to send here.");
        JsonFields.takesNone(null, "Nothing to send here.");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"name\": \"a\"}",
                "{\"name\": null}",
                "{\"\": 1}",
                "[]",
                "[{}]",
                "\"\"",
                "\"text\"",
                "0",
                "false"
            })
    void requestThatSendsSomethingIsRefusedWhereNoFieldsAreTaken(String body) {
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class,
                        () -> JsonFields.takesNone(json.readTree(body), "Nothing to send here."));

        assertThat(refused).hasMessage("Nothing to send here.");
        assertThat(refused.field()).as("no field is to blame").isNull();
    }

    @Test
    void usualAnswerToFieldsWhereNoneAreTakenSaysSo() {
        assertThat(JsonFields.NO_FIELDS_MESSAGE).isEqualTo("This URL takes no fields.");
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

    private JsonFields times(String body) {
        return JsonFields.of(json.readTree(body), Set.of("from", "to"));
    }

    private JsonFields numbers(String body) {
        return JsonFields.of(json.readTree(body), Set.of("count"));
    }
}
