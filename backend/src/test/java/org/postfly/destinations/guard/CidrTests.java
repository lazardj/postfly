package org.postfly.destinations.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class CidrTests {

    @ParameterizedTest
    @CsvSource({
        "10.0.0.0/8, 10.0.0.0",
        "10.0.0.0/8, 10.255.255.255",
        "172.16.0.0/12, 172.16.0.0",
        "172.16.0.0/12, 172.31.255.255",
        "192.168.0.0/16, 192.168.200.7",
        "100.64.0.0/10, 100.127.255.255",
        "192.0.2.7/32, 192.0.2.7",
        "192.0.2.7, 192.0.2.7",
        "0.0.0.0/0, 203.0.113.9",
        "128.0.0.0/1, 255.255.255.255",
        "192.0.2.128/25, 192.0.2.128",
        "192.0.2.254/31, 192.0.2.255",
        "fc00::/7, fc00::1",
        "fc00::/7, fdff:ffff:ffff:ffff:ffff:ffff:ffff:ffff",
        "fe80::/10, febf::1",
        "2001:db8::/32, 2001:db8:ffff::1",
        "2001:db8::7/128, 2001:db8::7",
        "2001:db8::7, 2001:db8::7",
        "::/0, 2606:4700:4700::1111",
        "2001:db8:0:8000::/49, 2001:db8:0:8000::1",
    })
    void blockHoldsTheAddressesThatStartWithItsBits(String block, String address) {
        assertThat(Cidr.of(block).contains(address(address))).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "10.0.0.0/8, 9.255.255.255",
        "10.0.0.0/8, 11.0.0.0",
        "172.16.0.0/12, 172.15.255.255",
        "172.16.0.0/12, 172.32.0.0",
        "192.168.0.0/16, 192.169.0.0",
        "100.64.0.0/10, 100.63.255.255",
        "100.64.0.0/10, 100.128.0.0",
        "192.0.2.7/32, 192.0.2.6",
        "192.0.2.7, 192.0.2.8",
        "128.0.0.0/1, 127.255.255.255",
        "192.0.2.128/25, 192.0.2.127",
        "192.0.2.254/31, 192.0.2.253",
        "fc00::/7, fe00::1",
        "fc00::/7, fbff::1",
        "fe80::/10, fec0::1",
        "2001:db8::/32, 2001:db9::1",
        "2001:db8::7/128, 2001:db8::8",
        "2001:db8:0:8000::/49, 2001:db8:0:7fff::1",
    })
    void blockDoesNotHoldOtherAddresses(String block, String address) {
        assertThat(Cidr.of(block).contains(address(address))).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "0.0.0.0/0, ::1",
        "10.0.0.0/8, a00::1",
        "::/0, 10.0.0.1",
        "::/96, 0.0.0.1",
    })
    void ipv4BlockHoldsNoIpv6AddressAndTheOtherWayRound(String block, String address) {
        assertThat(Cidr.of(block).contains(address(address))).isFalse();
    }

    @Test
    void bitsOfTheAddressAfterTheOnesThatCountAreIgnored() {
        Cidr block = Cidr.of("10.1.2.3/8");

        assertThat(block.contains(address("10.200.0.1"))).isTrue();
        assertThat(block.contains(address("11.1.2.3"))).isFalse();
        assertThat(Cidr.of("2001:db8::ffff/32").contains(address("2001:db8:1::1"))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "example.com",
                "example.com/8",
                "localhost",
                "10",
                "10.0",
                "10.0.0",
                "10.0.0.0.0",
                "10.0.0.256",
                "999.0.0.1",
                "10.0.0.0/33",
                "10.0.0.0/-1",
                "10.0.0.0/",
                "10.0.0.0/8/8",
                "10.0.0.0/a",
                "10.0.0.0/ 8",
                " 10.0.0.0/8",
                "10.0.0.0 /8",
                "0x0a.0.0.1",
                "2001:db8::/129",
                "2001:db8::/",
                "2001:zz8::/32",
                "1:2:3:4:5:6:7:8:9",
                ":",
                "/8",
                "/"
            })
    void textThatIsNotABlockIsNotRead(String text) {
        assertThat(Cidr.parse(text)).isEmpty();
        assertThatThrownBy(() -> Cidr.of(text)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"192.0.2.7", "0.0.0.0", "255.255.255.255", "::1", "::", "2001:db8::7"})
    void readsAnAddressInTheUsualForm(String text) {
        assertThat(Cidr.address(text)).contains(address(text));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "example.com",
                "localhost",
                "127.1",
                "2130706433",
                "0x7f000001",
                "10.0.0",
                "256.1.1.1",
                "1.2.3.4.5",
                "1.2.3.4 ",
                "2001:zz8::1",
                "not:an:address"
            })
    void nameOrUnusualNumberIsNotAnAddressAndIsNotLookedUp(String text) {
        assertThat(Cidr.address(text)).isEmpty();
    }

    private static InetAddress address(String literal) {
        return InetAddress.ofLiteral(literal);
    }
}
