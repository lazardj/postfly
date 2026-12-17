package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.Header;

class OutboundHeadersTests {

    @Test
    void headersOfTheEventArePassedOnInTheirOrderAndCase() {
        List<Header> received =
                List.of(
                        new Header("X-GitHub-Event", "push"),
                        new Header("content-type", "application/json"),
                        new Header("X-Twice", "one"),
                        new Header("User-Agent", "GitHub-Hookshot/abc"),
                        new Header("X-Twice", "two"),
                        new Header("Authorization", "Bearer from-the-source"));

        assertThat(OutboundHeaders.build(received, List.of(), List.of())).isEqualTo(received);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Connection",
                "Keep-Alive",
                "Proxy-Authenticate",
                "Proxy-Authorization",
                "Proxy-Connection",
                "TE",
                "Trailer",
                "Transfer-Encoding",
                "Upgrade",
                "Host",
                "Content-Length",
                "Expect",
                "Accept-Encoding",
                "Cookie",
                "Postfly-Event-Id",
                "Postfly-Delivery-Id",
                "Postfly-Attempt",
                "Idempotency-Key",
                "Postfly-Signature",
                "Postfly-Test"
            })
    void headerThatIsNotForTheDestinationIsLeftOut(String name) {
        Header kept = new Header("X-Kept", "yes");

        for (String spelling : List.of(name, name.toLowerCase(), name.toUpperCase())) {
            List<Header> received = List.of(new Header(spelling, "value"), kept);

            assertThat(OutboundHeaders.build(received, List.of(), List.of()))
                    .as(spelling)
                    .containsExactly(kept);
        }
    }

    @Test
    void headersThatTheSourceNamedAsItsConnectionsOwnAreLeftOut() {
        List<Header> received =
                List.of(
                        new Header("X-Hop", "1"),
                        new Header("connection", "keep-alive, X-Hop ,x-other"),
                        new Header("X-Other", "2"),
                        new Header("X-Kept", "3"),
                        new Header("Connection", "X-Later"),
                        new Header("X-Later", "4"));

        assertThat(OutboundHeaders.build(received, List.of(), List.of()))
                .containsExactly(new Header("X-Kept", "3"));
    }

    @Test
    void headerOfTheDestinationReplacesTheOneOfTheEvent() {
        List<Header> received =
                List.of(
                        new Header("authorization", "Bearer from-the-source"),
                        new Header("X-Kept", "yes"),
                        new Header("AUTHORIZATION", "Bearer another"));
        List<Header> ofDestination =
                List.of(new Header("Authorization", "Bearer tok"), new Header("X-Team", "billing"));

        assertThat(OutboundHeaders.build(received, ofDestination, List.of()))
                .containsExactly(
                        new Header("X-Kept", "yes"),
                        new Header("Authorization", "Bearer tok"),
                        new Header("X-Team", "billing"));
    }

    @Test
    void headerOfPostflyReplacesEveryOtherOne() {
        List<Header> received = List.of(new Header("x-trace", "source"), new Header("X-Kept", "1"));
        List<Header> ofDestination =
                List.of(new Header("X-Trace", "destination"), new Header("X-Team", "billing"));
        List<Header> ofPostfly = List.of(new Header("X-TRACE", "postfly"));

        assertThat(OutboundHeaders.build(received, ofDestination, ofPostfly))
                .containsExactly(
                        new Header("X-Kept", "1"),
                        new Header("X-Team", "billing"),
                        new Header("X-TRACE", "postfly"));
    }

    @Test
    void headersOfTheDestinationAreReadInTheirOrder() throws Exception {
        List<Header> headers =
                OutboundHeaders.ofDestination(
                        json("{\"X-B\": \"1\", \"Authorization\": \"Bearer tok\", \"x-a\": \"\"}"));

        assertThat(headers)
                .containsExactly(
                        new Header("X-B", "1"),
                        new Header("Authorization", "Bearer tok"),
                        new Header("x-a", ""));
    }

    @Test
    void destinationWithAnEmptyObjectAddsNothing() throws Exception {
        assertThat(OutboundHeaders.ofDestination(json("{}"))).isEmpty();
    }

    @Test
    void valueOfTheDestinationThatIsNotAsciiIsSentAsUtf8() throws Exception {
        List<Header> headers = OutboundHeaders.ofDestination(json("{\"X-Name\": \"café €\"}"));

        byte[] onTheWire = headers.getFirst().value().getBytes(StandardCharsets.ISO_8859_1);
        assertThat(onTheWire).isEqualTo("café €".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void tabInAValueOfTheDestinationIsKept() throws Exception {
        assertThat(OutboundHeaders.ofDestination(json("{\"X-A\": \"one\\ttwo\"}")))
                .containsExactly(new Header("X-A", "one\ttwo"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "not json",
                "{\"X-A\": \"cut off",
                "[]",
                "[{\"X-A\": \"1\"}]",
                "\"X-A: 1\"",
                "null",
                "7"
            })
    void headersOfTheDestinationMustBeAnObject(String stored) {
        assertThatThrownBy(() -> OutboundHeaders.ofDestination(json(stored)))
                .isInstanceOf(UnusableDestinationException.class)
                .hasMessage("The destination's headers cannot be read.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"7", "true", "null", "[\"s3cret-value\"]", "{\"a\": \"s3cret-value\"}"})
    void valueOfTheDestinationMustBeText(String value) {
        assertThatThrownBy(() -> OutboundHeaders.ofDestination(json("{\"X-A\": " + value + "}")))
                .isInstanceOf(UnusableDestinationException.class)
                .hasMessage("The destination's header X-A has a value that is not text.");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "X A",
                "X-A ",
                " X-A",
                "X-A\\r\\nX-B",
                "X\\tA",
                "X-\u00c4",
                "X\\u007fA",
                "X\\u0000A",
                "X\\u001fA"
            })
    void nameOfTheDestinationMustBeAHeaderName(String name) {
        assertThatThrownBy(
                        () -> OutboundHeaders.ofDestination(json("{\"" + name + "\": \"value\"}")))
                .isInstanceOf(UnusableDestinationException.class)
                .hasMessage("One of the destination's headers has a name that is not valid.");
    }

    @Test
    void nameOfTheDestinationCannotHaveACharacterThatSeparatesThingsInHttp() {
        for (char separator : "\"(),/:;<=>?@[\\]{}".toCharArray()) {
            String inJson =
                    separator == '"' || separator == '\\' ? "\\" + separator : "" + separator;

            for (String name : List.of("X" + inJson + "A", inJson + "X", "X" + inJson)) {
                assertThatThrownBy(() ->
                                OutboundHeaders.ofDestination(
                                        json("{\"" + name + "\": \"value\"}")))
                        .as(name)
                        .isInstanceOf(UnusableDestinationException.class)
                        .hasMessage(
                                "One of the destination's headers has a name that is not valid.");
            }
        }
    }

    @Test
    void nameOfTheDestinationCanHaveEveryCharacterOfAHeaderName() throws Exception {
        String name = "aZ09!#$%&'*+-.^_`|~";

        assertThat(OutboundHeaders.ofDestination(json("{\"" + name + "\": \"value\"}")))
                .containsExactly(new Header(name, "value"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Host",
                "host",
                "Content-Length",
                "Transfer-Encoding",
                "CONNECTION",
                "Keep-Alive",
                "Proxy-Authenticate",
                "Proxy-Authorization",
                "Proxy-Connection",
                "TE",
                "Trailer",
                "Upgrade",
                "Expect",
                "Accept-Encoding",
                "Postfly-Event-Id",
                "Postfly-Delivery-Id",
                "Postfly-Attempt",
                "idempotency-key",
                "Postfly-Signature",
                "Postfly-Test",
                "postfly-test"
            })
    void destinationCannotSetWhatPostflyDecides(String name) {
        assertThatThrownBy(
                        () -> OutboundHeaders.ofDestination(json("{\"" + name + "\": \"value\"}")))
                .isInstanceOf(UnusableDestinationException.class)
                .hasMessage(
                        "The destination's header "
                                + name
                                + " cannot be set. Postfly decides it for every request.");
    }

    @Test
    void destinationCanSendACookie() throws Exception {
        assertThat(OutboundHeaders.ofDestination(json("{\"Cookie\": \"session=abc\"}")))
                .containsExactly(new Header("Cookie", "session=abc"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "s3cret\\r\\nX-Injected: 1",
                "s3cret\\nX-Injected: 1",
                "s3cret\\r",
                "s3cret\\u0000",
                "\\u0001s3cret",
                "s3cret\\u001f",
                "s3cret\\u007f"
            })
    void valueOfTheDestinationCannotHaveControlCharacters(String value) {
        assertThatThrownBy(() ->
                        OutboundHeaders.ofDestination(
                                json("{\"Authorization\": \"" + value + "\"}")))
                .isInstanceOf(UnusableDestinationException.class)
                .hasMessage(
                        "The destination's header Authorization has a line break or another"
                                + " control character in its value.")
                .hasMessageNotContaining("s3cret");
    }

    private static byte[] json(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
