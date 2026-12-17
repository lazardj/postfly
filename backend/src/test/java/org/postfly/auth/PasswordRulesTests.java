package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.InvalidInputException;

class PasswordRulesTests {

    private static final String TOO_SHORT =
            "The password is too short. It needs at least 12 characters.";
    private static final String TOO_LONG =
            "The password is too long. It can have up to 128 characters.";

    @ParameterizedTest
    @ValueSource(
            strings = {
                "twelve chars",
                "            ",
                "correct horse battery staple",
                "pa${nope}ss#{1+1}'\"\\ $",
                "лозинка-од-12",
                "密码密码密码密码密码密码"
            })
    void passwordsThatAreAccepted(String password) {
        assertThatCode(() -> PasswordRules.check(password)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @NullAndEmptySource
    void missingPasswordIsAskedFor(String password) {
        assertThat(rejection(password)).hasMessage("Enter a password.");
    }

    @Test
    void passwordHasAtLeast12Characters() {
        assertThatCode(() -> PasswordRules.check("a".repeat(12))).doesNotThrowAnyException();
        assertThat(rejection("a".repeat(11))).hasMessage(TOO_SHORT);
        assertThat(rejection("a")).hasMessage(TOO_SHORT);
    }

    @Test
    void passwordHasAtMost128Characters() {
        assertThatCode(() -> PasswordRules.check("a".repeat(128))).doesNotThrowAnyException();
        assertThat(rejection("a".repeat(129))).hasMessage(TOO_LONG);
    }

    /** Java stores an emoji as two chars. To the person who types it, it is one character. */
    @Test
    void charactersAreCountedAsAPersonCountsThem() {
        String emoji = "🔑";

        assertThat(rejection(emoji.repeat(11)))
                .as("11 characters, although they are 22 chars")
                .hasMessage(TOO_SHORT);
        assertThatCode(() -> PasswordRules.check(emoji.repeat(12))).doesNotThrowAnyException();
        assertThatCode(() -> PasswordRules.check(emoji.repeat(128)))
                .as("128 characters, although they are 256 chars")
                .doesNotThrowAnyException();
        assertThat(rejection(emoji.repeat(129))).hasMessage(TOO_LONG);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a password from a file\n",
                "a password from a file\r\n",
                "a password\twith a tab",
                "a password with \u0000",
                "a password with \u007f",
                "a password with \u0085"
            })
    void passwordThatCannotBeTypedIsRejected(String password) {
        assertThat(rejection(password))
                .hasMessage(
                        "The password has a line break or another character that cannot be"
                                + " typed.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"short-S3cr", "unTypable-S3cret\n"})
    void rejectionNeverRepeatsThePassword(String password) {
        String secretPart = password.strip();
        String tooLong = secretPart.repeat(20);

        assertThat(rejection(password)).hasMessageNotContaining(secretPart);
        assertThat(rejection(tooLong)).hasMessage(TOO_LONG);
    }

    @Test
    void rejectionNamesTheFieldOfTheApi() {
        assertThat(rejection("short").field()).isEqualTo("password");
    }

    private static InvalidInputException rejection(String password) {
        InvalidInputException rejection =
                catchThrowableOfType(
                        InvalidInputException.class, () -> PasswordRules.check(password));
        assertThat(rejection).as("rejection of the password").isNotNull();
        return rejection;
    }
}
