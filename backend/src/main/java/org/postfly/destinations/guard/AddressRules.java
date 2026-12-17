package org.postfly.destinations.guard;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import org.postfly.common.Cidr;

/** Sorts IP addresses into the ones Postfly sends to, and the ones it may not. */
final class AddressRules {

    /** What kind of address it is, for the decision whether to send there. */
    enum Kind {
        /** An address on the public internet. */
        PUBLIC,
        /** An address that is only reachable from inside a network, or not at all. */
        PRIVATE,
        /** An address that Postfly never sends to, whatever the settings. */
        NEVER
    }

    /**
     * @param what the address in words, to complete "10.0.0.5 is ...": "a private network address"
     */
    record Verdict(Kind kind, String what) {}

    private record Range(String text, Cidr block, Kind kind, String what) {

        Range(String text, Kind kind, String what) {
            this(text, Cidr.of(text), kind, what);
        }
    }

    private static final Verdict PUBLIC = new Verdict(Kind.PUBLIC, "a public address");

    private static final String METADATA = "an address of a cloud provider's instance services";

    /**
     * The first block that holds an address decides. The blocks that are never sent to come first:
     * some of them lie inside a private block.
     *
     * <p>Link-local addresses are where cloud providers serve instance metadata, which includes
     * credentials: 169.254.169.254 at AWS, Google Cloud, Azure and Oracle. The single addresses are
     * the metadata and platform endpoints that are not link-local, as each provider's documentation
     * gives them.
     */
    private static final List<Range> RANGES =
            List.of(
                    new Range("169.254.0.0/16", Kind.NEVER, "a link-local address"),
                    new Range("fe80::/10", Kind.NEVER, "a link-local address"),
                    // AWS: instance metadata at fd00:ec2::254, other instance services nearby.
                    new Range("fd00:ec2::/32", Kind.NEVER, METADATA),
                    // Google Cloud: instance metadata on IPv6-only instances.
                    new Range("fd20:ce::254", Kind.NEVER, METADATA),
                    // Oracle Cloud: instance metadata on IPv6-only interfaces.
                    new Range("fd00:c1::a9fe:a9fe", Kind.NEVER, METADATA),
                    // Alibaba Cloud: instance metadata.
                    new Range("100.100.100.200", Kind.NEVER, METADATA),
                    // Azure: the platform address that virtual machines get their setup from.
                    new Range("168.63.129.16", Kind.NEVER, METADATA),
                    new Range("127.0.0.0/8", Kind.PRIVATE, "a loopback address"),
                    new Range("::1", Kind.PRIVATE, "a loopback address"),
                    new Range("10.0.0.0/8", Kind.PRIVATE, "a private network address"),
                    new Range("172.16.0.0/12", Kind.PRIVATE, "a private network address"),
                    new Range("192.168.0.0/16", Kind.PRIVATE, "a private network address"),
                    new Range("fc00::/7", Kind.PRIVATE, "a private network address"),
                    new Range("fec0::/10", Kind.PRIVATE, "a private network address"),
                    new Range("100.64.0.0/10", Kind.PRIVATE, "a shared address of a provider"),
                    new Range("0.0.0.0/8", Kind.PRIVATE, "an address of this host"),
                    new Range("::", Kind.PRIVATE, "an address of this host"),
                    new Range("224.0.0.0/4", Kind.PRIVATE, "a multicast address"),
                    new Range("ff00::/8", Kind.PRIVATE, "a multicast address"),
                    new Range("192.0.0.0/24", Kind.PRIVATE, "a reserved address"),
                    new Range("192.0.2.0/24", Kind.PRIVATE, "a reserved address"),
                    new Range("192.88.99.0/24", Kind.PRIVATE, "a reserved address"),
                    new Range("198.18.0.0/15", Kind.PRIVATE, "a reserved address"),
                    new Range("198.51.100.0/24", Kind.PRIVATE, "a reserved address"),
                    new Range("203.0.113.0/24", Kind.PRIVATE, "a reserved address"),
                    new Range("240.0.0.0/4", Kind.PRIVATE, "a reserved address"),
                    new Range("64:ff9b:1::/48", Kind.PRIVATE, "a reserved address"),
                    new Range("100::/64", Kind.PRIVATE, "a reserved address"),
                    new Range("2001::/23", Kind.PRIVATE, "a reserved address"),
                    new Range("2001:db8::/32", Kind.PRIVATE, "a reserved address"),
                    new Range("3fff::/20", Kind.PRIVATE, "a reserved address"),
                    new Range("5f00::/16", Kind.PRIVATE, "a reserved address"));

    // IPv6 addresses that stand for an IPv4 address. A request to one of them ends up at the IPv4
    // address, so that one decides.
    private static final Cidr IPV4_COMPATIBLE = Cidr.of("::/96");
    private static final Cidr NAT64 = Cidr.of("64:ff9b::/96");
    private static final Cidr SIX_TO_FOUR = Cidr.of("2002::/16");

    private AddressRules() {}

    /**
     * The blocks of a kind as they are written above, which is how the documentation lists them.
     */
    static List<String> blocks(Kind kind) {
        return RANGES.stream().filter(range -> range.kind() == kind).map(Range::text).toList();
    }

    static Verdict classify(InetAddress address) {
        for (Range range : RANGES) {
            if (range.block().contains(address)) {
                return new Verdict(range.kind(), range.what());
            }
        }
        if (address instanceof Inet6Address) {
            byte[] bytes = address.getAddress();
            if (isIpv4Mapped(bytes)
                    || IPV4_COMPATIBLE.contains(address)
                    || NAT64.contains(address)) {
                return classify(ipv4(bytes, 12));
            }
            if (SIX_TO_FOUR.contains(address)) {
                return classify(ipv4(bytes, 2));
            }
        }
        return PUBLIC;
    }

    /**
     * Whether the address is in ::ffff:0:0/96. That block cannot be written as text here, because
     * Java reads such text as the IPv4 address. A DNS answer can still carry one as IPv6.
     */
    private static boolean isIpv4Mapped(byte[] ipv6) {
        for (int i = 0; i < 10; i++) {
            if (ipv6[i] != 0) {
                return false;
            }
        }
        return ipv6[10] == (byte) 0xFF && ipv6[11] == (byte) 0xFF;
    }

    private static InetAddress ipv4(byte[] ipv6, int from) {
        try {
            return InetAddress.getByAddress(
                    new byte[] {ipv6[from], ipv6[from + 1], ipv6[from + 2], ipv6[from + 3]});
        } catch (UnknownHostException e) {
            // Thrown for a wrong number of bytes only, and there are always four here.
            throw new IllegalStateException(e);
        }
    }
}
