package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.InvalidInputException;

class EmailAddressTests {

    @Test
    void addressIsStoredWithoutSpacesAroundItAndInLowerCase() {
        assertThat(EmailAddress.normalize("  Ana.Kovac@Example.TEST \n"))
                .isEqualTo("ana.kovac@example.test");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ana@example.test",
                "admin@localhost",
                "ana+postfly@mail.example.test",
                "a@b",
                "željko@пример.test"
            })
    void addressesThatAreAccepted(String address) {
        assertThat(EmailAddress.normalize(address)).isEqualTo(address);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "\t\n"})
    void missingAddressIsAskedFor(String address) {
        assertThat(rejection(address)).hasMessage("Enter an email address.");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ana",
                "ana@",
                "@example.test",
                "@",
                "ana@@example.test",
                "ana@example@test",
                "ana kovac@example.test",
                "ana@exam ple.test",
                "ana kovac@example.test",
                "ana@example.test\u0000",
                "ana\u0007@example.test",
                "ana@exam\nple.test"
            })
    void whatIsNotAnAddressIsRejected(String address) {
        assertThat(rejection(address)).hasMessage("This is not an email address.");
    }

    @Test
    void addressCanHaveUpTo254Characters() {
        String longest = "a".repeat(254 - "@example.test".length()) + "@example.test";

        assertThat(EmailAddress.normalize(longest)).hasSize(254);
        assertThat(rejection("a" + longest))
                .hasMessage("The email address is too long. It can have up to 254 characters.");
    }

    @Test
    void rejectionNamesTheFieldOfTheApi() {
        assertThat(rejection("ana").field()).isEqualTo("email");
    }

    private static InvalidInputException rejection(String address) {
        InvalidInputException rejection =
                catchThrowableOfType(
                        InvalidInputException.class, () -> EmailAddress.normalize(address));
        assertThat(rejection).as("rejection of <%s>", address).isNotNull();
        return rejection;
    }
}
