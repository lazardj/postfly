package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class TrustedProxiesTests {

    private static final TrustedProxies PROXIES =
            TrustedProxies.parse("10.0.0.0/8, 192.168.1.1, fd00::/8");

    // The setting

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", ",", " , ,"})
    void settingWithoutEntriesNamesNoProxy(String setting) {
        TrustedProxies proxies = TrustedProxies.parse(setting);

        assertThat(proxies.isEmpty()).isTrue();
        assertThat(proxies.has("127.0.0.1")).isFalse();
        assertThat(proxies.has("10.0.0.1")).isFalse();
        assertThat(proxies.has("::1")).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "127.0.0.1, 127.0.0.1",
        "10.1.2.3, 10.1.2.3",
        "172.16.0.0/12, 172.16.0.0",
        "172.16.0.0/12, 172.20.0.3",
        "'127.0.0.1, 172.16.0.0/12', 172.31.255.255",
        "'127.0.0.1,172.16.0.0/12', 127.0.0.1",
        "' 127.0.0.1 ,, ::1 ', 0:0:0:0:0:0:0:1",
        "::1, ::1",
        "fd00::/8, fd12:3456::7",
        "FD00::/8, fd12:3456::7",
        "0.0.0.0/0, 203.0.113.9",
    })
    void requestFromAnAddressOfTheListComesFromAProxy(String setting, String address) {
        TrustedProxies proxies = TrustedProxies.parse(setting);

        assertThat(proxies.isEmpty()).isFalse();
        assertThat(proxies.has(address)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "127.0.0.1, 127.0.0.2",
        "127.0.0.1, 203.0.113.9",
        "172.16.0.0/12, 172.32.0.1",
        "172.16.0.0/12, 172.15.255.255",
        "172.16.0.0/12, 10.0.0.1",
        "127.0.0.1, ::1",
        "::1, 127.0.0.1",
        "0.0.0.0/0, ::1",
        "10.0.0.0/8, localhost",
        "10.0.0.0/8, ''",
        "10.0.0.0/8, 10.0.0",
        "10.0.0.0/8, 10.0.0.1:8080",
        "10.0.0.0/8, unknown",
    })
    void requestFromAnyOtherAddressDoesNot(String setting, String address) {
        assertThat(TrustedProxies.parse(setting).has(address)).isFalse();
    }

    @Test
    void requestWithoutAnAddressDoesNotComeFromAProxy() {
        assertThat(PROXIES.has(null)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "proxy",
                "caddy.internal",
                "localhost",
                "private",
                "*",
                "10.0.0",
                "10.0.0.0/33",
                "::1/129",
                "10.0.0.0/8/8",
                "10.0.0.0-10.0.0.9",
                "10.0.0.1:8080",
                "http://10.0.0.1",
                "true"
            })
    void entryThatIsNoAddressAndNoBlockIsRefused(String entry) {
        assertThatThrownBy(() -> TrustedProxies.parse("127.0.0.1, " + entry))
                .isInstanceOf(InvalidTrustedProxiesException.class)
                .hasMessage(
                        "POSTFLY_TRUSTED_PROXIES has an entry that cannot be used: \""
                                + entry
                                + "\".");
    }

    // The client

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "10.0.0.1 | 203.0.113.9 | 203.0.113.9",
                "10.0.0.1 | 203.0.113.9, 10.0.0.2 | 203.0.113.9",
                "10.0.0.1 | 203.0.113.9, 10.0.0.2, 192.168.1.1 | 203.0.113.9",
                "10.0.0.1 | 203.0.113.9 ,10.0.0.2 | 203.0.113.9",
                "fd00::1 | 203.0.113.9, fd00::2 | 203.0.113.9",
                "10.0.0.1 | 2001:DB8::9 | 2001:db8:0:0:0:0:0:9",
                "10.0.0.1 | 192.168.1.2 | 192.168.1.2",
                "10.0.0.1 | 192.168.1.2, 192.168.1.1 | 192.168.1.2",
            })
    void clientIsTheFirstAddressFromTheEndThatIsNoProxy(
            String peer, String forwardedFor, String client) {
        assertThat(PROXIES.clientOf(peer, List.of(forwardedFor))).isEqualTo(client);
    }

    /** Whoever sends a request can put anything into the header. The proxy adds to its end. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "198.51.100.7, 203.0.113.9 | 203.0.113.9",
                "10.0.0.5, 203.0.113.9 | 203.0.113.9",
                "127.0.0.1, 203.0.113.9 | 203.0.113.9",
                "1.1.1.1, 2.2.2.2, 203.0.113.9, 10.0.0.2 | 203.0.113.9",
                "10.0.0.5, 10.0.0.6, 203.0.113.9, 10.0.0.2 | 203.0.113.9",
            })
    void whatTheClientPutIntoTheHeaderItselfIsNotBelieved(String forwardedFor, String client) {
        assertThat(PROXIES.clientOf("10.0.0.1", List.of(forwardedFor))).isEqualTo(client);
    }

    /** The list is believed as far as it can be checked, and no further. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "unknown | 10.0.0.1",
                "'' | 10.0.0.1",
                "203.0.113.9, | 10.0.0.1",
                "203.0.113.9, unknown | 10.0.0.1",
                "203.0.113.9:4711 | 10.0.0.1",
                "[2001:db8::9]:4711 | 10.0.0.1",
                "client.example.test | 10.0.0.1",
                "203.0.113.9, unknown, 10.0.0.2 | 10.0.0.2",
                "203.0.113.9, , 10.0.0.2 | 10.0.0.2",
                "203.0.113.9, 10.0.0.2x, 10.0.0.2 | 10.0.0.2",
            })
    void whatIsNoAddressEndsTheList(String forwardedFor, String client) {
        assertThat(PROXIES.clientOf("10.0.0.1", List.of(forwardedFor))).isEqualTo(client);
    }

    @Test
    void proxyThatNamesNoClientIsTakenForTheClient() {
        assertThat(PROXIES.clientOf("10.0.0.1", List.of())).isEqualTo("10.0.0.1");
    }

    @Test
    void addressFurthestAwayIsTheClientWhenEveryAddressIsAProxy() {
        assertThat(PROXIES.clientOf("10.0.0.1", List.of("10.0.0.3, 10.0.0.2")))
                .isEqualTo("10.0.0.3");
    }

    @Test
    void headersAreReadOneAfterTheOther() {
        assertThat(PROXIES.clientOf("10.0.0.1", List.of("198.51.100.7", "203.0.113.9, 10.0.0.2")))
                .isEqualTo("203.0.113.9");
        assertThat(PROXIES.clientOf("10.0.0.1", List.of("203.0.113.9", "10.0.0.2")))
                .isEqualTo("203.0.113.9");
        assertThat(PROXIES.clientOf("10.0.0.1", List.of("198.51.100.7, 203.0.113.9", "unknown")))
                .isEqualTo("10.0.0.1");
    }

    /** So that one client has one address, however a proxy writes it. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "2001:db8::9 | 2001:db8:0:0:0:0:0:9",
                "2001:DB8:0:0:0:0:0:9 | 2001:db8:0:0:0:0:0:9",
                "2001:0db8:0000::0009 | 2001:db8:0:0:0:0:0:9",
                "203.0.113.9 | 203.0.113.9",
            })
    void addressOfTheClientIsWrittenInOneForm(String written, String client) {
        assertThat(PROXIES.clientOf("10.0.0.1", List.of(written))).isEqualTo(client);
        assertThat(TrustedProxies.parse("::/0").clientOf(written, List.of())).isEqualTo(client);
    }
}
