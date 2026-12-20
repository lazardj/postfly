package org.postfly.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** The token that opens the metrics, and what it opens. */
class MetricsTokenTests {

    private static final String TOKEN = "a3f9c2e1b7d84f6a9e0c5b2d7f1a8e3c";

    @ParameterizedTest
    @NullAndEmptySource
    void withoutASettingThereIsNoTokenAndNothingOpens(String setting) {
        MetricsToken none = MetricsToken.parse(setting);

        assertThat(none.isSet()).isFalse();
        assertThat(none.opens("Bearer " + TOKEN)).isFalse();
        assertThat(none.opens("Bearer ")).isFalse();
        assertThat(none.opens("")).isFalse();
        assertThat(none.opens(null)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Bearer " + TOKEN,
                "bearer " + TOKEN,
                "BEARER " + TOKEN,
                "Bearer   " + TOKEN,
                " Bearer " + TOKEN + " "
            })
    void tokenOpensAsABearerToken(String authorization) {
        MetricsToken token = MetricsToken.parse(TOKEN);

        assertThat(token.isSet()).isTrue();
        assertThat(token.opens(authorization)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                TOKEN,
                "Bearer",
                "Bearer ",
                "Bearer" + TOKEN,
                "Bearer\t" + TOKEN,
                "Bearer \t" + TOKEN,
                "Basic " + TOKEN,
                "Bearer " + TOKEN + "0",
                "Bearer " + "0" + TOKEN,
                "Bearer a3f9c2e1b7d84f6a9e0c5b2d7f1a8e3",
                "Bearer A3F9C2E1B7D84F6A9E0C5B2D7F1A8E3C",
                "Bearer " + TOKEN + " " + TOKEN,
                "Bearer pf_" + TOKEN
            })
    void nothingElseOpens(String authorization) {
        assertThat(MetricsToken.parse(TOKEN).opens(authorization)).isFalse();
    }

    @Test
    void nothingOpensWithoutAHeader() {
        assertThat(MetricsToken.parse(TOKEN).opens(null)).isFalse();
    }

    @Test
    void tokenOfTheShortestLengthIsTaken() {
        String shortest = "x".repeat(MetricsToken.SHORTEST);

        assertThat(MetricsToken.parse(shortest).opens("Bearer " + shortest)).isTrue();
        assertThat(MetricsToken.SHORTEST).isEqualTo(32);
    }

    @Test
    void shorterTokenIsRefusedWithoutBeingRepeated() {
        String shorter = "y".repeat(MetricsToken.SHORTEST - 1);

        assertThatThrownBy(() -> MetricsToken.parse(shorter))
                .isInstanceOf(InvalidMetricsTokenException.class)
                .hasMessage("POSTFLY_METRICS_TOKEN must have at least 32 characters.")
                .message()
                .doesNotContain(shorter);
    }

    /** A header carries visible ASCII as it is: anything else a client or a proxy may change. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                TOKEN + " ",
                " " + TOKEN,
                "a3f9c2e1b7d84f6a 9e0c5b2d7f1a8e3c",
                TOKEN + "\t",
                TOKEN + "\n",
                TOKEN + "\u0000",
                TOKEN + "\u007f",
                TOKEN + "é",
                TOKEN + " "
            })
    void tokenWithACharacterThatAHeaderDoesNotCarryIsRefusedWithoutBeingRepeated(String token) {
        assertThatThrownBy(() -> MetricsToken.parse(token))
                .isInstanceOf(InvalidMetricsTokenException.class)
                .hasMessage(
                        "POSTFLY_METRICS_TOKEN can have letters, digits and punctuation only: no"
                                + " spaces, no line breaks and no other characters.")
                .message()
                .doesNotContain(TOKEN);
    }

    @Test
    void punctuationIsTaken() {
        String token = "!#$%&'*+-.^_`|~:;<>=?@[]{}()/\\,\"" + TOKEN;

        assertThat(MetricsToken.parse(token).opens("Bearer " + token)).isTrue();
    }

    @Test
    void tokenIsNotGivenOutByItsText() {
        assertThat(MetricsToken.parse(TOKEN))
                .hasToString("MetricsToken[set]")
                .asString()
                .doesNotContain(TOKEN);
        assertThat(MetricsToken.parse("")).hasToString("MetricsToken[not set]");
    }
}
