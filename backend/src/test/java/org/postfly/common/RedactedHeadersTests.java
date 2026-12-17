package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.RedactedHeaders.HeaderView;

class RedactedHeadersTests {

    // The setting

    @Test
    void namesAreReadFromAListWithCommas() {
        RedactedHeaders redacted = RedactedHeaders.parse("Authorization,Cookie,X-My-Signature");

        assertThat(redacted.isEmpty()).isFalse();
        assertThat(redacted.names()).containsExactly("authorization", "cookie", "x-my-signature");
        assertThat(redacted.has("Authorization")).isTrue();
        assertThat(redacted.has("Cookie")).isTrue();
        assertThat(redacted.has("X-My-Signature")).isTrue();
        assertThat(redacted.has("Content-Type")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"authorization", "AUTHORIZATION", "Authorization", "aUtHoRiZaTiOn"})
    void caseOfANameMakesNoDifference(String name) {
        assertThat(RedactedHeaders.parse("Authorization").has(name)).isTrue();
        assertThat(RedactedHeaders.parse(name).has("Authorization")).isTrue();
    }

    @Test
    void nameIsTheWholeNameOfAHeader() {
        RedactedHeaders redacted = RedactedHeaders.parse("X-Hub-Signature");

        assertThat(redacted.has("X-Hub-Signature")).isTrue();
        assertThat(redacted.has("X-Hub-Signature-256")).isFalse();
        assertThat(redacted.has("X-Hub")).isFalse();
        assertThat(redacted.has("Hub-Signature")).isFalse();
        assertThat(redacted.has(" X-Hub-Signature")).isFalse();
        assertThat(redacted.has("")).isFalse();
        assertThat(redacted.has(null)).isFalse();
    }

    @Test
    void spacesAroundAnEntryAndEmptyEntriesAreLeftOut() {
        RedactedHeaders redacted =
                RedactedHeaders.parse(" Authorization , Cookie,\n  Set-Cookie,, ,X-Token,");

        assertThat(redacted.names())
                .containsExactly("authorization", "cookie", "set-cookie", "x-token");
    }

    @Test
    void nameThatIsThereTwiceCountsOnce() {
        RedactedHeaders redacted = RedactedHeaders.parse("Cookie,cookie,COOKIE,Authorization");

        assertThat(redacted.names()).containsExactly("authorization", "cookie");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "   ", ",", " , ,, ", "\n"})
    void settingWithNothingInItNamesNoHeader(String setting) {
        RedactedHeaders redacted = RedactedHeaders.parse(setting);

        assertThat(redacted.isEmpty()).isTrue();
        assertThat(redacted.names()).isEmpty();
        assertThat(redacted.has("Authorization")).isFalse();
        assertThat(redacted.has("")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Auth orization",
                "Authorization: Bearer abc",
                "X-Töken",
                "Authorization;Cookie",
                "Cookie,\"Authorization\"",
                "Authorization,Coo kie",
                "[Authorization]",
                "X-Token=1",
                "(all)"
            })
    void entryThatCannotBeTheNameOfAHeaderIsRefusedAndNotRepeated(String setting) {
        assertThatThrownBy(() -> RedactedHeaders.parse(setting))
                .isInstanceOf(InvalidRedactedHeadersException.class)
                .hasMessage(
                        "POSTFLY_REDACTED_HEADERS has an entry that cannot be the name of a"
                                + " header.");
    }

    @Test
    void nameCanBeAsLongAsTheNameOfAHeaderThatSomeoneEnters() {
        String longest = "x".repeat(Header.NAME_MAX);

        assertThat(RedactedHeaders.parse(longest).has(longest)).isTrue();
        assertThatThrownBy(() -> RedactedHeaders.parse(longest + "x"))
                .isInstanceOf(InvalidRedactedHeadersException.class);
    }

    // What is shown of headers

    @Test
    void headersAreShownInTheirOrderWithTheValuesOfThoseThatAreNotNamed() {
        RedactedHeaders redacted = RedactedHeaders.parse("Authorization,X-Hub-Signature-256");

        List<HeaderView> shown =
                redacted.shown(
                        List.of(
                                new Header("Content-Type", "application/json"),
                                new Header("authorization", "Bearer tok_s3cret"),
                                new Header("X-Tag", "b"),
                                new Header("X-HUB-SIGNATURE-256", "sha256=abc"),
                                new Header("X-Tag", "a"),
                                new Header("X-Empty", "")));

        assertThat(shown)
                .containsExactly(
                        new HeaderView("Content-Type", "application/json", false),
                        new HeaderView("authorization", null, true),
                        new HeaderView("X-Tag", "b", false),
                        new HeaderView("X-HUB-SIGNATURE-256", null, true),
                        new HeaderView("X-Tag", "a", false),
                        new HeaderView("X-Empty", "", false));
    }

    @Test
    void everyHeaderOfANameThatRepeatsIsShownWithoutItsValue() {
        RedactedHeaders redacted = RedactedHeaders.parse("Set-Cookie");

        List<HeaderView> shown =
                redacted.shown(
                        List.of(
                                new Header("Set-Cookie", "a=1"),
                                new Header("set-cookie", "b=2"),
                                new Header("Set-Cookie", "")));

        assertThat(shown)
                .containsExactly(
                        new HeaderView("Set-Cookie", null, true),
                        new HeaderView("set-cookie", null, true),
                        new HeaderView("Set-Cookie", null, true));
    }

    @Test
    void withNoNameSetEveryValueIsShown() {
        List<HeaderView> shown =
                RedactedHeaders.parse("")
                        .shown(
                                List.of(
                                        new Header("Authorization", "Bearer tok_s3cret"),
                                        new Header("Cookie", "a=1")));

        assertThat(shown)
                .containsExactly(
                        new HeaderView("Authorization", "Bearer tok_s3cret", false),
                        new HeaderView("Cookie", "a=1", false));
    }

    // The headers of an event, whose source checks a signature

    @Test
    void headerThatCarriesTheSignatureOfTheSourceIsShownWithoutItsValueAlthoughItIsNotNamed() {
        RedactedHeaders redacted = RedactedHeaders.parse("Authorization");

        List<HeaderView> shown =
                redacted.shown(
                        List.of(
                                new Header("Content-Type", "application/json"),
                                new Header("x-shop-signature", "c2lnbmF0dXJl"),
                                new Header("Authorization", "Bearer tok_s3cret"),
                                new Header("X-Shop-Signature", "b3RoZXI="),
                                new Header("X-Shop-Signature-Info", "v1")),
                        List.of("X-Shop-Signature"));

        assertThat(shown)
                .containsExactly(
                        new HeaderView("Content-Type", "application/json", false),
                        new HeaderView("x-shop-signature", null, true),
                        new HeaderView("Authorization", null, true),
                        new HeaderView("X-Shop-Signature", null, true),
                        new HeaderView("X-Shop-Signature-Info", "v1", false));
    }

    @Test
    void severalHeadersCanCarryASignatureAndTheirCaseMakesNoDifference() {
        List<HeaderView> shown =
                RedactedHeaders.parse("Cookie")
                        .shown(
                                List.of(
                                        new Header("X-Hub-Signature", "sha1=abc"),
                                        new Header("X-Hub-Signature-256", "sha256=abc"),
                                        new Header("X-GitHub-Event", "ping")),
                                List.of("x-hub-signature-256", "X-HUB-SIGNATURE"));

        assertThat(shown)
                .containsExactly(
                        new HeaderView("X-Hub-Signature", null, true),
                        new HeaderView("X-Hub-Signature-256", null, true),
                        new HeaderView("X-GitHub-Event", "ping", false));
    }

    @Test
    void sourceThatChecksNoSignatureHasItsHeadersShownByTheListAlone() {
        RedactedHeaders redacted = RedactedHeaders.parse("Authorization");
        List<Header> headers =
                List.of(
                        new Header("Authorization", "Bearer tok_s3cret"),
                        new Header("X-Shop-Signature", "c2lnbmF0dXJl"));

        assertThat(redacted.shown(headers, List.of())).isEqualTo(redacted.shown(headers));
        assertThat(redacted.shown(headers, List.of()).get(1).value()).isEqualTo("c2lnbmF0dXJl");
    }

    /** Whoever set the list to nothing asked for every value, and gets this one too. */
    @Test
    void withNoNameSetTheSignatureIsShownToo() {
        List<HeaderView> shown =
                RedactedHeaders.parse("")
                        .shown(
                                List.of(
                                        new Header("Authorization", "Bearer tok_s3cret"),
                                        new Header("X-Shop-Signature", "c2lnbmF0dXJl")),
                                List.of("X-Shop-Signature"));

        assertThat(shown)
                .containsExactly(
                        new HeaderView("Authorization", "Bearer tok_s3cret", false),
                        new HeaderView("X-Shop-Signature", "c2lnbmF0dXJl", false));
    }

    /** The header of one source is not left out for the events of the next one. */
    @Test
    void whatOneSourceChecksDoesNotJoinTheList() {
        RedactedHeaders redacted = RedactedHeaders.parse("Authorization");
        List<Header> headers = List.of(new Header("X-Shop-Signature", "c2lnbmF0dXJl"));

        redacted.shown(headers, List.of("X-Shop-Signature"));

        assertThat(redacted.names()).containsExactly("authorization");
        assertThat(redacted.has("X-Shop-Signature")).isFalse();
        assertThat(redacted.shown(headers).get(0).value()).isEqualTo("c2lnbmF0dXJl");
    }

    @Test
    void missingHeadersOfAnEventAreShownAsMissing() {
        RedactedHeaders redacted = RedactedHeaders.parse("Authorization");

        assertThat(redacted.shown(null, List.of("X-Shop-Signature"))).isNull();
        assertThat(redacted.shown(List.of(), List.of("X-Shop-Signature"))).isEmpty();
    }

    @Test
    void noHeadersAreShownAsNoHeadersAndMissingOnesAsMissing() {
        RedactedHeaders redacted = RedactedHeaders.parse("Authorization");

        assertThat(redacted.shown(List.of())).isEmpty();
        assertThat(redacted.shown(null)).isNull();
    }

    @Test
    void whatIsShownCannotBeChanged() {
        List<HeaderView> shown =
                RedactedHeaders.parse("Cookie").shown(List.of(new Header("X-Tag", "a")));

        assertThatThrownBy(() -> shown.add(new HeaderView("X-Tag", "b", false)))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // The log

    @Test
    void toStringOfAShownHeaderLeavesOutItsValue() {
        assertThat(new HeaderView("X-Api-Token", "tok_s3cret", false))
                .hasToString("HeaderView[X-Api-Token]");
        assertThat(new HeaderView("Authorization", null, true))
                .hasToString("HeaderView[Authorization]");
    }

    @Test
    void toStringHasTheNames() {
        assertThat(RedactedHeaders.parse("Cookie,Authorization"))
                .hasToString("RedactedHeaders[authorization, cookie]");
        assertThat(RedactedHeaders.parse("")).hasToString("RedactedHeaders[]");
    }
}
