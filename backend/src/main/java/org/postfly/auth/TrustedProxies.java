package org.postfly.auth;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.postfly.common.Cidr;

/**
 * The reverse proxies in front of Postfly, as the setting {@value #VARIABLE} names them: IP
 * addresses and blocks of addresses.
 *
 * <p>A proxy passes a request on and says in headers what it knows about it: who sent it ({@code
 * X-Forwarded-For}) and whether it came over HTTPS ({@code X-Forwarded-Proto}). Postfly believes
 * these headers on a request that comes from one of these addresses, and on no other request,
 * because anyone can send them.
 */
final class TrustedProxies {

    static final String VARIABLE = "POSTFLY_TRUSTED_PROXIES";

    private final List<Cidr> blocks;

    private TrustedProxies(List<Cidr> blocks) {
        this.blocks = List.copyOf(blocks);
    }

    /**
     * Reads the setting: entries with commas between them. Nothing, or only spaces, is no proxy.
     *
     * @throws InvalidTrustedProxiesException if an entry is not an address or a block of addresses
     */
    static TrustedProxies parse(String setting) {
        List<Cidr> blocks = new ArrayList<>();
        for (String part : setting == null ? new String[0] : setting.split(",")) {
            String entry = part.strip();
            if (entry.isEmpty()) {
                continue;
            }
            Cidr block =
                    Cidr.parse(entry)
                            .orElseThrow(() ->
                                    new InvalidTrustedProxiesException(
                                            VARIABLE
                                                    + " has an entry that cannot be used: \""
                                                    + entry
                                                    + "\"."));
            blocks.add(block);
        }
        return new TrustedProxies(blocks);
    }

    /** Whether no proxy is named, so that nobody's headers are believed. */
    boolean isEmpty() {
        return blocks.isEmpty();
    }

    /**
     * Whether a request from this address comes from a proxy.
     *
     * @param address as the server gives it. What is not an IP address is not a proxy.
     */
    boolean has(String address) {
        return address != null && Cidr.address(address).filter(this::has).isPresent();
    }

    private boolean has(InetAddress address) {
        return blocks.stream().anyMatch(block -> block.contains(address));
    }

    /**
     * The address of the client that a request comes from, by what the proxies say.
     *
     * <p>Every proxy adds the address it got the request from at the end of {@code
     * X-Forwarded-For}. So the list is read from its end, and it is believed only as far as the
     * proxies reach: the first address that is not a proxy of this list is the client. What stands
     * before it is what the client sent itself, and that may be anything.
     *
     * @param peer the address that the request came from, which is a proxy
     * @param forwardedFor the values of the {@code X-Forwarded-For} headers, in the order sent
     * @return the address in the form that Java writes it in, so that one client always has the
     *     same. If the proxies name no client, the address furthest from Postfly that is known.
     */
    String clientOf(String peer, List<String> forwardedFor) {
        List<String> hops = new ArrayList<>();
        for (String value : forwardedFor) {
            for (String hop : value.split(",", -1)) {
                hops.add(hop.strip());
            }
        }
        String furthestKnown = Cidr.address(peer).map(InetAddress::getHostAddress).orElse(peer);
        for (int i = hops.size() - 1; i >= 0; i--) {
            Optional<InetAddress> address = Cidr.address(hops.get(i));
            if (address.isEmpty()) {
                // Not an address. Whatever stands before it came past something that cannot be
                // checked, so the list is believed no further.
                return furthestKnown;
            }
            furthestKnown = address.get().getHostAddress();
            if (!has(address.get())) {
                return furthestKnown;
            }
        }
        return furthestKnown;
    }
}
