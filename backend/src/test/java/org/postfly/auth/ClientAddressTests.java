package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ClientAddressTests {

    @ParameterizedTest
    @CsvSource({
        "203.0.113.9, 203.0.113.9",
        "127.0.0.1, 127.0.0.1",
        "' 203.0.113.9 ', 203.0.113.9",
        "10.1.2.3, 10.1.2.3",
    })
    void ipv4AddressStandsForItself(String remoteAddress, String sender) {
        assertThat(ClientAddress.of(remoteAddress)).isEqualTo(sender);
    }

    /** One customer of an internet provider has every address of such a network. */
    @ParameterizedTest
    @CsvSource({
        "2001:db8:1:2:3:4:5:6, 2001:db8:1:2:0:0:0:0/64",
        "2001:db8:1:2::1, 2001:db8:1:2:0:0:0:0/64",
        "' 2001:db8:1:2::1 ', 2001:db8:1:2:0:0:0:0/64",
        "2001:DB8:1:2:ffff:ffff:ffff:ffff, 2001:db8:1:2:0:0:0:0/64",
        "2001:db8:1:3::1, 2001:db8:1:3:0:0:0:0/64",
        "2001:db8:1:2::, 2001:db8:1:2:0:0:0:0/64",
        "::1, 0:0:0:0:0:0:0:0/64",
        "0:0:0:0:0:0:0:1, 0:0:0:0:0:0:0:0/64",
        "fd12:3456:789a:1::7, fd12:3456:789a:1:0:0:0:0/64",
    })
    void ipv6AddressStandsForItsNetwork(String remoteAddress, String sender) {
        assertThat(ClientAddress.of(remoteAddress)).isEqualTo(sender);
    }

    @Test
    void twoAddressesOfOneIpv6NetworkAreOneSender() {
        assertThat(ClientAddress.of("2001:db8:1:2::1"))
                .isEqualTo(ClientAddress.of("2001:db8:1:2:9999::1"))
                .isNotEqualTo(ClientAddress.of("2001:db8:1:3::1"));
    }

    /** An IPv4 address that a server shows in the IPv6 way of writing it. */
    @Test
    void ipv4AddressWrittenAsIpv6IsThatIpv4Address() {
        assertThat(ClientAddress.of("::ffff:203.0.113.9")).isEqualTo("203.0.113.9");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "\t"})
    void requestsWithoutAnAddressAreOneSender(String remoteAddress) {
        assertThat(ClientAddress.of(remoteAddress)).isEqualTo("unknown");
    }

    /** Whatever the server gives in place of an address is counted by what it is. */
    @ParameterizedTest
    @CsvSource({"localhost, localhost", "' somewhere ', somewhere", "1.2.3, 1.2.3"})
    void whatIsNoAddressStandsForItself(String remoteAddress, String sender) {
        assertThat(ClientAddress.of(remoteAddress)).isEqualTo(sender);
    }
}
