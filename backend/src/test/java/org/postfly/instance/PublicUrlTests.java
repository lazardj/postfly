package org.postfly.instance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PublicUrlTests {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://localhost:8080",
                "https://postfly.example.test",
                "https://postfly.example.test:8443",
                "http://127.0.0.1:8080",
                "http://[::1]:8080",
                "https://example.test/postfly",
                "https://example.test/tools/postfly",
                "HTTPS://Postfly.Example.test",
            })
    void addressOfAWebServerIsTakenAsItIs(String setting) {
        assertThat(PublicUrl.parse(setting).value()).isEqualTo(setting);
    }

    /** What is shown has {@code /in/} and a slug put after it. */
    @ParameterizedTest
    @CsvSource({
        "https://postfly.example.test/, https://postfly.example.test",
        "https://postfly.example.test//, https://postfly.example.test",
        "https://example.test/postfly/, https://example.test/postfly",
        "'  https://postfly.example.test  ', https://postfly.example.test",
        "'https://postfly.example.test\n', https://postfly.example.test",
    })
    void slashAtTheEndAndBlanksAroundAreLeftOut(String setting, String expected) {
        assertThat(PublicUrl.parse(setting).value()).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t\n"})
    void settingOfNothingIsRefused(String setting) {
        assertThatThrownBy(() -> PublicUrl.parse(setting))
                .isInstanceOf(InvalidPublicUrlException.class)
                .hasMessage("POSTFLY_PUBLIC_URL is empty.");
    }

    @Test
    void settingThatIsMissingIsRefused() {
        assertThatThrownBy(() -> PublicUrl.parse(null))
                .isInstanceOf(InvalidPublicUrlException.class)
                .hasMessage("POSTFLY_PUBLIC_URL is empty.");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "postfly.example.test",
                "postfly.example.test:8080",
                "//postfly.example.test",
                "/postfly",
                "ftp://postfly.example.test",
                "ws://postfly.example.test",
                "javascript:alert(1)",
                "mailto:admin@example.test",
                "file:///etc/passwd",
            })
    void addressThatIsNotOfAWebServerIsRefused(String setting) {
        assertThatThrownBy(() -> PublicUrl.parse(setting))
                .isInstanceOf(InvalidPublicUrlException.class)
                .hasMessage("POSTFLY_PUBLIC_URL does not start with http:// or https://.");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http:///in",
                "http:localhost",
                "https://:8443",
                "https://postfly_internal.test",
                "https://postfly.example.test:port",
                "https://postfly.example.test:0",
                "https://postfly.example.test:65536",
                "https://postfly.example.test:99999",
            })
    void addressWithoutAHostThatCanBeUsedIsRefused(String setting) {
        assertThatThrownBy(() -> PublicUrl.parse(setting))
                .isInstanceOf(InvalidPublicUrlException.class)
                .hasMessage("POSTFLY_PUBLIC_URL has no host name and port that can be used.");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://",
                "https://",
                "https://postfly example.test",
                "https://postfly.example.test/a b",
                "https://postfly.example.test/<in>",
                "https://postfly.example.test/%zz",
                "https://[::1",
            })
    void addressThatCannotBeReadIsRefused(String setting) {
        assertThatThrownBy(() -> PublicUrl.parse(setting))
                .isInstanceOf(InvalidPublicUrlException.class)
                .hasMessage("POSTFLY_PUBLIC_URL is not an address that can be read.");
    }

    @ParameterizedTest
    @CsvSource({
        "https://postfly.example.test?tenant=1, 'has a query string, the part from the \"?\" on'",
        "https://postfly.example.test/?, 'has a query string, the part from the \"?\" on'",
        "https://postfly.example.test#top, 'has a fragment, the part from the \"#\" on'",
        "https://postfly.example.test/#, 'has a fragment, the part from the \"#\" on'",
    })
    void addressWithMoreThanAPathIsRefused(String setting, String what) {
        assertThatThrownBy(() -> PublicUrl.parse(setting))
                .isInstanceOf(InvalidPublicUrlException.class)
                .hasMessage("POSTFLY_PUBLIC_URL %s.".formatted(what));
    }

    /** The address is shown to whoever opens the web UI or reads the log of a start. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://admin:s3cret-pa55word@postfly.example.test",
                "https://s3cret-pa55word@postfly.example.test",
                "https://admin:@postfly.example.test/postfly",
            })
    void addressWithAPasswordInItIsRefusedAndNotRepeated(String setting) {
        assertThatThrownBy(() -> PublicUrl.parse(setting))
                .isInstanceOf(InvalidPublicUrlException.class)
                .hasMessage("POSTFLY_PUBLIC_URL has a user name or a password in it.")
                .hasMessageNotContaining("s3cret")
                .hasMessageNotContaining("admin");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ftp://admin:s3cret-pa55word@postfly.example.test",
                "https://admin:s3cret-pa55word@postfly example.test",
                "https://postfly.example.test:99999/s3cret-pa55word",
                "https://postfly.example.test/?token=s3cret-pa55word",
                "https://postfly.example.test/#s3cret-pa55word",
            })
    void noRefusalRepeatsTheSetting(String setting) {
        assertThatThrownBy(() -> PublicUrl.parse(setting))
                .isInstanceOf(InvalidPublicUrlException.class)
                .hasMessageNotContaining("s3cret")
                .hasMessageNotContaining("example.test")
                .hasMessageEndingWith(".");
    }

    @Test
    void addressIsWhatItIsWrittenAs() {
        assertThat(PublicUrl.parse("https://postfly.example.test/"))
                .hasToString("https://postfly.example.test");
    }
}
