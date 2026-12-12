package org.postfly.destinations.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.destinations.guard.AddressRules.Kind;
import org.postfly.destinations.guard.AddressRules.Verdict;

class AddressRulesTests {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "1.1.1.1",
                "8.8.8.8",
                "93.184.216.34",
                "9.255.255.255",
                "11.0.0.0",
                "100.63.255.255",
                "100.128.0.0",
                "126.255.255.255",
                "128.0.0.1",
                "168.63.129.15",
                "168.63.129.17",
                "169.253.255.255",
                "169.255.0.0",
                "172.15.255.255",
                "172.32.0.0",
                "192.0.1.1",
                "192.0.3.1",
                "192.167.255.255",
                "192.169.0.0",
                "198.17.255.255",
                "198.20.0.0",
                "223.255.255.255",
                "2606:4700:4700::1111",
                "2001:4860:4860::8888",
                "2a00:1450:4001::1",
                "2001:200::1",
                "2001:db7::1",
                "2001:db9::1",
                // Stand for the public IPv4 address 8.8.8.8.
                "64:ff9b::808:808",
                "2002:808:808::1"
            })
    void addressOnTheInternetIsPublic(String address) {
        assertThat(kind(address)).isEqualTo(Kind.PUBLIC);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "127.0.0.1",
                "127.255.255.255",
                "::1",
                "10.0.0.0",
                "10.255.255.255",
                "172.16.0.0",
                "172.31.255.255",
                "192.168.0.1",
                "192.168.255.255",
                "fc00::1",
                "fd12:3456:789a::1",
                "fdff:ffff::1",
                "fec0::1",
                "100.64.0.0",
                "100.127.255.255",
                "0.0.0.0",
                "0.1.2.3",
                "::",
                "224.0.0.1",
                "239.255.255.255",
                "ff02::1",
                "192.0.0.1",
                "192.0.2.1",
                "192.88.99.1",
                "198.18.0.1",
                "198.19.255.255",
                "198.51.100.7",
                "203.0.113.9",
                "240.0.0.1",
                "255.255.255.255",
                "2001:db8::1",
                "2001::1",
                "2001:1ff::1",
                "100::1",
                "64:ff9b:1::1",
                "3fff::1",
                "5f00::1",
                // Next to the addresses that are never sent to, but not among them.
                "100.100.100.199",
                "100.100.100.201",
                "fd00:ec1::254",
                "fd00:ec3::254",
                "fd20:ce::253",
                "fd00:c1::a9fe:a9ff",
                // Stand for the private IPv4 addresses 10.0.0.1, 127.0.0.1 and 192.168.1.1.
                "64:ff9b::a00:1",
                "64:ff9b::7f00:1",
                "2002:c0a8:101::1",
                "::10.0.0.1"
            })
    void addressThatIsNotOnTheInternetIsPrivate(String address) {
        assertThat(kind(address)).isEqualTo(Kind.PRIVATE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                // Link-local: instance metadata at AWS, Google Cloud, Azure and Oracle Cloud.
                "169.254.169.254",
                "169.254.0.0",
                "169.254.255.255",
                "169.254.170.2",
                "fe80::1",
                "fe80::a9fe:a9fe",
                "febf:ffff::1",
                // AWS, Google Cloud and Oracle Cloud over IPv6.
                "fd00:ec2::254",
                "fd00:ec2::23",
                "fd00:ec2:ffff::1",
                "fd20:ce::254",
                "fd00:c1::a9fe:a9fe",
                // Alibaba Cloud, and the Azure platform address.
                "100.100.100.200",
                "168.63.129.16",
                // Stand for 169.254.169.254.
                "::ffff:169.254.169.254",
                "64:ff9b::a9fe:a9fe",
                "2002:a9fe:a9fe::1",
                "::169.254.169.254"
            })
    void addressOfCloudInstanceServicesIsNeverSentTo(String address) {
        assertThat(kind(address)).isEqualTo(Kind.NEVER);
    }

    @Test
    void saysWhatAnAddressIs() {
        assertThat(what("169.254.169.254")).isEqualTo("a link-local address");
        assertThat(what("fe80::1")).isEqualTo("a link-local address");
        assertThat(what("fd00:ec2::254"))
                .isEqualTo("an address of a cloud provider's instance services");
        assertThat(what("100.100.100.200"))
                .isEqualTo("an address of a cloud provider's instance services");
        assertThat(what("127.0.0.1")).isEqualTo("a loopback address");
        assertThat(what("::1")).isEqualTo("a loopback address");
        assertThat(what("10.1.2.3")).isEqualTo("a private network address");
        assertThat(what("fd12::1")).isEqualTo("a private network address");
        assertThat(what("100.64.0.1")).isEqualTo("a shared address of a provider");
        assertThat(what("0.0.0.0")).isEqualTo("an address of this host");
        assertThat(what("224.0.0.1")).isEqualTo("a multicast address");
        assertThat(what("192.0.2.1")).isEqualTo("a reserved address");
        assertThat(what("8.8.8.8")).isEqualTo("a public address");
        assertThat(what("64:ff9b::a00:1"))
                .as("named after the IPv4 address it stands for")
                .isEqualTo("a private network address");
    }

    /**
     * Java reads the text ::ffff:10.0.0.1 as the IPv4 address, but an answer from DNS can hold the
     * same sixteen bytes as an IPv6 address. A connection to it goes to the IPv4 address.
     */
    @Test
    void ipv6AddressThatStandsForAnIpv4AddressIsJudgedByThatOne() throws UnknownHostException {
        assertThat(mapped("169.254.169.254")).isInstanceOf(Inet6Address.class);
        assertThat(AddressRules.classify(mapped("169.254.169.254")))
                .isEqualTo(new Verdict(Kind.NEVER, "a link-local address"));
        assertThat(AddressRules.classify(mapped("100.100.100.200")).kind()).isEqualTo(Kind.NEVER);
        assertThat(AddressRules.classify(mapped("127.0.0.1")))
                .isEqualTo(new Verdict(Kind.PRIVATE, "a loopback address"));
        assertThat(AddressRules.classify(mapped("10.0.0.1")).kind()).isEqualTo(Kind.PRIVATE);
        assertThat(AddressRules.classify(mapped("8.8.8.8")).kind()).isEqualTo(Kind.PUBLIC);
    }

    @Test
    void ipv6AddressThatOnlyLooksLikeTheMappedFormIsJudgedAsItIs() throws UnknownHostException {
        byte[] bytes = mapped("169.254.169.254").getAddress();
        bytes[0] = 0x26;

        assertThat(AddressRules.classify(InetAddress.getByAddress(bytes)).kind())
                .isEqualTo(Kind.PUBLIC);

        bytes = mapped("169.254.169.254").getAddress();
        bytes[10] = (byte) 0xFE;

        assertThat(AddressRules.classify(InetAddress.getByAddress(bytes)).kind())
                .isEqualTo(Kind.PUBLIC);

        bytes = mapped("169.254.169.254").getAddress();
        bytes[11] = (byte) 0xFE;

        assertThat(AddressRules.classify(InetAddress.getByAddress(bytes)).kind())
                .isEqualTo(Kind.PUBLIC);

        bytes = mapped("169.254.169.254").getAddress();
        bytes[9] = 1;

        assertThat(AddressRules.classify(InetAddress.getByAddress(bytes)).kind())
                .isEqualTo(Kind.PUBLIC);
    }

    /** The IPv4 address as the IPv6 address ::ffff:a.b.c.d, which Java does not turn back. */
    private static InetAddress mapped(String ipv4) throws UnknownHostException {
        byte[] bytes = new byte[16];
        bytes[10] = (byte) 0xFF;
        bytes[11] = (byte) 0xFF;
        System.arraycopy(InetAddress.ofLiteral(ipv4).getAddress(), 0, bytes, 12, 4);
        return Inet6Address.getByAddress(null, bytes, 0);
    }

    private static Kind kind(String address) {
        return AddressRules.classify(InetAddress.ofLiteral(address)).kind();
    }

    private static String what(String address) {
        return AddressRules.classify(InetAddress.ofLiteral(address)).what();
    }
}
