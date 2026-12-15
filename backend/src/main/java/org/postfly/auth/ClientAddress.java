package org.postfly.auth;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Optional;
import org.postfly.common.Cidr;

/** The address that a request comes from, as the limit on sign-in attempts counts it. */
final class ClientAddress {

    /** For a request whose address the server does not know. All of them count as one sender. */
    static final String UNKNOWN = "unknown";

    /** An internet provider gives one customer this many leading bits of an IPv6 address. */
    private static final int BYTES_OF_AN_IPV6_NETWORK = 8;

    private ClientAddress() {}

    /**
     * Names the sender of a request by its address.
     *
     * <p>An IPv4 address stands for itself. An IPv6 address stands for its {@code /64} network: one
     * customer of an internet provider has all the addresses of such a network, and more than
     * anyone could count, so that a limit for each single address would limit nothing.
     *
     * @param remoteAddress the address of the request, as the request gives it
     */
    static String of(String remoteAddress) {
        if (remoteAddress == null || remoteAddress.isBlank()) {
            return UNKNOWN;
        }
        Optional<InetAddress> address = Cidr.address(remoteAddress.strip());
        if (address.isEmpty()) {
            return remoteAddress.strip();
        }
        if (address.get() instanceof Inet6Address ipv6) {
            return networkOf(ipv6) + "/64";
        }
        return address.get().getHostAddress();
    }

    private static String networkOf(Inet6Address address) {
        byte[] bytes = address.getAddress();
        for (int i = BYTES_OF_AN_IPV6_NETWORK; i < bytes.length; i++) {
            bytes[i] = 0;
        }
        try {
            return InetAddress.getByAddress(bytes).getHostAddress();
        } catch (UnknownHostException e) {
            // Cannot happen: this is thrown for an array of the wrong length only.
            throw new IllegalStateException(e);
        }
    }
}
