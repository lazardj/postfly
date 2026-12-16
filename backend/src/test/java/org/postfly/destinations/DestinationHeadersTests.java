package org.postfly.destinations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.InvalidInputException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DestinationHeadersTests {

    private static final String INVALID_NAME =
            "One of the headers has a name that cannot be the name of an HTTP header. A name has"
                    + " up to 100 characters: letters, digits, hyphens and a few other signs,"
                    + " without spaces.";

    private final JsonMapper json = JsonMapper.shared();

    // What is stored

    @Test
    void storedHeadersAreReadInTheirOrder() throws Exception {
        DestinationHeaders headers =
                read("{\"X-B\": \"2\", \"Authorization\": \"Bearer t\", \"X-A\": \"1\"}");

        assertThat(headers.names()).containsExactly("X-B", "Authorization", "X-A");
        assertThat(headers.isEmpty()).isFalse();
    }

    @Test
    void storedObjectWithoutHeadersIsNoHeaders() throws Exception {
        assertThat(read("{}").names()).isEmpty();
        assertThat(read("{}").isEmpty()).isTrue();
        assertThat(DestinationHeaders.none().isEmpty()).isTrue();
        assertThat(DestinationHeaders.none().names()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "not json",
                "{\"X-A\": ",
                "null",
                "[]",
                "[{\"X-A\": \"1\"}]",
                "\"X-A: 1\"",
                "5",
                "{\"X-A\": 5}",
                "{\"X-A\": null}",
                "{\"X-A\": true}",
                "{\"X-A\": [\"1\"]}",
                "{\"X-A\": {\"value\": \"1\"}}",
                "{\"X-A\": \"1\", \"X-B\": 2}"
            })
    void whatIsNoObjectWithATextForEachNameCannotBeRead(String stored) {
        assertThatThrownBy(() -> read(stored)).isInstanceOf(DestinationHeaders.Unreadable.class);
    }

    @Test
    void headersAreWrittenAsTheyAreKept() throws Exception {
        String stored = "{\"X-B\":\"2\",\"Authorization\":\"Bearer t\",\"X-Name\":\"café €\"}";

        assertThat(new String(read(stored).toJson(), StandardCharsets.UTF_8)).isEqualTo(stored);
        assertThat(new String(DestinationHeaders.none().toJson(), StandardCharsets.UTF_8))
                .isEqualTo("{}");
    }

    @Test
    void whatIsWrittenIsReadBackTheSame() throws Exception {
        DestinationHeaders headers =
                DestinationHeaders.none()
                        .with(change("{\"X-A\": \"a \\\"quoted\\\" \\\\ value\", \"X-B\": \"ü\"}"));

        DestinationHeaders readBack = DestinationHeaders.read(headers.toJson());

        assertThat(readBack.names()).containsExactly("X-A", "X-B");
        assertThat(valuesOf(readBack)).containsExactly("a \"quoted\" \\ value", "ü");
    }

    // A change

    @Test
    void changeSetsTheHeadersThatItNamesWithAText() throws Exception {
        DestinationHeaders headers =
                DestinationHeaders.none()
                        .with(change("{\"Authorization\": \"Bearer t\", \"X-Env\": \"test\"}"));

        assertThat(headers.names()).containsExactly("Authorization", "X-Env");
        assertThat(valuesOf(headers)).containsExactly("Bearer t", "test");
    }

    @Test
    void headersThatTheChangeDoesNotNameStayAsTheyAre() throws Exception {
        DestinationHeaders headers =
                read("{\"X-A\": \"1\", \"X-B\": \"2\"}").with(change("{\"X-C\": \"3\"}"));

        assertThat(headers.names())
                .as("a new header goes to the end")
                .containsExactly("X-A", "X-B", "X-C");
        assertThat(valuesOf(headers)).containsExactly("1", "2", "3");
    }

    @Test
    void headerThatIsThereIsReplacedWhereItStands() throws Exception {
        DestinationHeaders headers =
                read("{\"X-A\": \"1\", \"X-B\": \"2\", \"X-C\": \"3\"}")
                        .with(change("{\"X-B\": \"new\"}"));

        assertThat(headers.names()).containsExactly("X-A", "X-B", "X-C");
        assertThat(valuesOf(headers)).containsExactly("1", "new", "3");
    }

    /** HTTP does not tell names apart by their case. */
    @Test
    void headerIsReplacedWhateverTheCaseOfItsNameAndTakesTheNewSpelling() throws Exception {
        DestinationHeaders headers =
                read("{\"X-A\": \"1\", \"authorization\": \"old\", \"X-C\": \"3\"}")
                        .with(change("{\"Authorization\": \"new\"}"));

        assertThat(headers.names()).containsExactly("X-A", "Authorization", "X-C");
        assertThat(valuesOf(headers)).containsExactly("1", "new", "3");
    }

    @Test
    void nullTakesAHeaderAwayWhateverTheCaseOfItsName() throws Exception {
        DestinationHeaders headers =
                read("{\"X-A\": \"1\", \"X-B\": \"2\", \"X-C\": \"3\"}")
                        .with(change("{\"x-b\": null}"));

        assertThat(headers.names()).containsExactly("X-A", "X-C");
        assertThat(valuesOf(headers)).containsExactly("1", "3");
    }

    @Test
    void takingAwayAHeaderThatIsNotThereChangesNothing() throws Exception {
        DestinationHeaders headers = read("{\"X-A\": \"1\"}").with(change("{\"X-B\": null}"));

        assertThat(headers.names()).containsExactly("X-A");
        assertThat(DestinationHeaders.none().with(change("{\"X-B\": null}")).isEmpty()).isTrue();
    }

    @Test
    void takingAwayTheLastHeaderLeavesNone() throws Exception {
        assertThat(read("{\"X-A\": \"1\"}").with(change("{\"X-A\": null}")).isEmpty()).isTrue();
    }

    @Test
    void oneChangeCanSetReplaceAndTakeAway() throws Exception {
        DestinationHeaders headers =
                read("{\"X-A\": \"1\", \"X-B\": \"2\", \"X-C\": \"3\"}")
                        .with(change("{\"X-D\": \"4\", \"X-A\": null, \"X-C\": \"new\"}"));

        assertThat(headers.names()).containsExactly("X-B", "X-C", "X-D");
        assertThat(valuesOf(headers)).containsExactly("2", "new", "4");
    }

    @Test
    void changeThatNamesNothingChangesNothing() throws Exception {
        DestinationHeaders headers = read("{\"X-A\": \"1\"}").with(change("{}"));

        assertThat(headers.names()).containsExactly("X-A");
        assertThat(valuesOf(headers)).containsExactly("1");
    }

    @Test
    void changeLeavesTheHeadersItStartedFromAsTheyWere() throws Exception {
        DestinationHeaders before = read("{\"X-A\": \"1\"}");

        before.with(change("{\"X-A\": null, \"X-B\": \"2\"}"));

        assertThat(before.names()).containsExactly("X-A");
    }

    /** What an older Postfly or a hand could have stored: one name in two spellings. */
    @Test
    void changeOfAHeaderThatIsStoredTwiceLeavesOne() throws Exception {
        DestinationHeaders stored = read("{\"X-A\": \"1\", \"X-B\": \"2\", \"x-a\": \"3\"}");

        assertThat(stored.with(change("{\"X-a\": \"new\"}")).names()).containsExactly("X-a", "X-B");
        assertThat(stored.with(change("{\"X-A\": null}")).names()).containsExactly("X-B");
    }

    @Test
    void valueIsKeptAsItWasEntered() throws Exception {
        String value = "  Bearer  tok\tén € \"x\"  ";
        ObjectNode change = json.createObjectNode().put("Authorization", value);

        assertThat(valuesOf(DestinationHeaders.none().with(change))).containsExactly(value);
    }

    // A change that cannot be used

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "X A",
                " X-A",
                "X-A ",
                "X-A:",
                "X-A: 1",
                "X(A)",
                "X/A",
                "X\"A",
                "X-Ä",
                "名前",
                "X\tA",
                "X\nA",
                "X\u0000A"
            })
    void nameThatIsNoHeaderNameIsRefusedWithoutRepeatingIt(String name) {
        ObjectNode change = json.createObjectNode().put(name, "value");

        InvalidInputException refused = refusal(DestinationHeaders.none(), change);

        assertThat(refused).hasMessage(INVALID_NAME);
        assertThat(refused.field()).isEqualTo("headers");
    }

    @Test
    void nameCanHaveAHundredCharactersAndNotOneMore() {
        String longest = "X-" + "a".repeat(98);

        assertThat(
                        DestinationHeaders.none()
                                .with(json.createObjectNode().put(longest, "v"))
                                .names())
                .containsExactly(longest);
        assertThat(
                        refusal(
                                DestinationHeaders.none(),
                                json.createObjectNode().put(longest + "a", "v")))
                .hasMessage(INVALID_NAME);
    }

    @Test
    void nameCanHaveEveryCharacterOfAHeaderName() {
        String name = "!#$%&'*+-.^_`|~0123456789ABCXYZabcxyz";

        assertThat(DestinationHeaders.none().with(json.createObjectNode().put(name, "v")).names())
                .containsExactly(name);
    }

    @Test
    void nameThatIsNoHeaderNameIsRefusedAlsoWhenItIsToBeTakenAway() {
        ObjectNode change = json.createObjectNode().putNull("X A");

        assertThat(refusal(DestinationHeaders.none(), change)).hasMessage(INVALID_NAME);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"X-A\": \"1\", \"x-a\": \"2\"}",
                "{\"X-A\": \"1\", \"x-a\": null}",
                "{\"X-A\": null, \"X-a\": null}",
                "{\"X-A\": \"1\", \"X-B\": \"2\", \"x-A\": \"3\"}"
            })
    void changeThatNamesAHeaderTwiceIsRefused(String change) throws Exception {
        InvalidInputException refused = refusal(read("{\"X-A\": \"old\"}"), change(change));

        assertThat(refused.getMessage())
                .matches("The request names the header [Xx]-[Aa] more than once\\.");
        assertThat(refused.field()).isEqualTo("headers");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"5", "5.5", "true", "false", "[]", "[\"a\"]", "{}", "{\"value\": \"a\"}"})
    void valueThatIsNeitherTextNorNullIsRefused(String value) {
        InvalidInputException refused =
                refusal(DestinationHeaders.none(), change("{\"X-A\": %s}".formatted(value)));

        assertThat(refused)
                .hasMessage(
                        "The value of the header X-A must be text, or null to take the header"
                                + " away.");
        assertThat(refused.field()).isEqualTo("headers");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   ", "\t", " \t "})
    void valueWithNothingInItIsRefused(String value) {
        ObjectNode change = json.createObjectNode().put("X-A", value);

        InvalidInputException refused = refusal(DestinationHeaders.none(), change);

        assertThat(refused)
                .hasMessage(
                        "The header X-A has no value. To take a header away, send null for it.");
        assertThat(refused.field()).isEqualTo("headers");
    }

    @Test
    void valueCanHaveFourThousandCharactersAndNotOneMore() {
        String longest = "v".repeat(4000);

        assertThat(DestinationHeaders.VALUE_MAX).isEqualTo(4000);
        assertThat(
                        valuesOf(
                                DestinationHeaders.none()
                                        .with(json.createObjectNode().put("X-A", longest))))
                .containsExactly(longest);
        InvalidInputException refused =
                refusal(
                        DestinationHeaders.none(),
                        json.createObjectNode().put("X-A", longest + "v"));
        assertThat(refused)
                .hasMessage("The value of the header X-A can have up to 4000 characters.");
        assertThat(refused.field()).isEqualTo("headers");
    }

    /** A character beyond the first 65,536 is two chars in Java, and one character to a person. */
    @Test
    void lengthOfAValueIsCountedInCharactersAndNotInJavaChars() {
        String longest = "🔑".repeat(4000);

        assertThat(
                        DestinationHeaders.none()
                                .with(json.createObjectNode().put("X-A", longest))
                                .names())
                .containsExactly("X-A");
        assertThat(
                        refusal(
                                DestinationHeaders.none(),
                                json.createObjectNode().put("X-A", longest + "🔑")))
                .hasMessage("The value of the header X-A can have up to 4000 characters.");
    }

    @Test
    void destinationCanHaveFiftyHeadersAndNotOneMore() throws Exception {
        assertThat(DestinationHeaders.MAX_COUNT).isEqualTo(50);
        DestinationHeaders fifty = DestinationHeaders.none().with(headers(1, 50));
        assertThat(fifty.names()).hasSize(50);

        InvalidInputException refused = refusal(fifty, change("{\"X-51\": \"v\"}"));
        assertThat(refused).hasMessage("A destination can have up to 50 headers.");
        assertThat(refused.field()).isEqualTo("headers");
        assertThat(refusal(DestinationHeaders.none(), headers(1, 51)))
                .hasMessage("A destination can have up to 50 headers.");
    }

    /** What counts is how many there are after the change. */
    @Test
    void destinationWithFiftyHeadersCanReplaceOneAndSwapOneForAnother() throws Exception {
        DestinationHeaders fifty = DestinationHeaders.none().with(headers(1, 50));

        assertThat(fifty.with(change("{\"x-7\": \"new\"}")).names()).hasSize(50);
        assertThat(fifty.with(change("{\"X-51\": \"v\", \"X-7\": null}")).names())
                .hasSize(50)
                .contains("X-51")
                .doesNotContain("X-7");
        assertThat(fifty.with(change("{\"X-7\": null, \"X-51\": \"v\"}")).names()).hasSize(50);
    }

    @Test
    void refusalNamesTheHeaderAndDoesNotRepeatItsValue() {
        String value = "Bearer do-not-repeat-" + "x".repeat(4000);

        InvalidInputException refused =
                refusal(
                        DestinationHeaders.none(),
                        json.createObjectNode().put("Authorization", value));

        assertThat(refused.getMessage()).contains("Authorization").doesNotContain("do-not-repeat");
    }

    /** A value is a token or a password, and what is printed can end up in a log. */
    @Test
    void textOfTheHeadersShowsTheirNamesAndNotTheirValues() throws Exception {
        DestinationHeaders headers =
                read("{\"Authorization\": \"Bearer do-not-print\", \"X-A\": \"1\"}");

        assertThat(headers).hasToString("DestinationHeaders[Authorization, X-A]");
    }

    // Helpers

    private static DestinationHeaders read(String stored) throws DestinationHeaders.Unreadable {
        return DestinationHeaders.read(stored.getBytes(StandardCharsets.UTF_8));
    }

    private JsonNode change(String change) {
        return json.readTree(change);
    }

    /** A change that sets the headers {@code X-<from>} to {@code X-<to>}. */
    private JsonNode headers(int from, int to) {
        ObjectNode change = json.createObjectNode();
        for (int i = from; i <= to; i++) {
            change.put("X-" + i, "v" + i);
        }
        return change;
    }

    private static InvalidInputException refusal(DestinationHeaders headers, JsonNode change) {
        return catchThrowableOfType(InvalidInputException.class, () -> headers.with(change));
    }

    /** The values, in the order of the headers, read from what would be stored. */
    private List<String> valuesOf(DestinationHeaders headers) {
        return json.readTree(headers.toJson()).valueStream().map(JsonNode::asString).toList();
    }
}
