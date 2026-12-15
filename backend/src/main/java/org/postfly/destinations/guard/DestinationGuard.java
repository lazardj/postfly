package org.postfly.destinations.guard;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Optional;
import org.postfly.common.Cidr;
import org.postfly.destinations.guard.AddressRules.Kind;

/**
 * Decides whether Postfly may send a request to a host. It stands between the URLs that people
 * enter as destinations and the network that Postfly runs in, so that a destination cannot be used
 * to reach what only Postfly can reach (server-side request forgery).
 *
 * <ul>
 *   <li>Link-local addresses and the other addresses of cloud instance services are never sent to.
 *       They serve credentials to whoever asks from inside.
 *   <li>Private, loopback and other addresses that are not on the public internet are sent to only
 *       if the settings allow private destinations.
 *   <li>If the settings have an allowlist, only what is on it is sent to.
 * </ul>
 *
 * <p>A host name is judged by the addresses it has right now, all of them. To keep that judgment
 * true, a request must go to one of the addresses that {@link Verdict.Allowed} carries, and not
 * look the name up again.
 */
public final class DestinationGuard {

    static final String ALLOW_PRIVATE_VARIABLE = "POSTFLY_DESTINATIONS_ALLOW_PRIVATE";

    /** What the guard says about a host. */
    public sealed interface Verdict {

        /**
         * Requests may be sent, to these addresses.
         *
         * @param addresses the addresses of the host, each of them checked
         */
        record Allowed(List<InetAddress> addresses) implements Verdict {

            public Allowed {
                addresses = List.copyOf(addresses);
            }
        }

        /**
         * Nothing may be sent. Trying again does not help, as long as the host and the settings
         * stay as they are.
         *
         * @param reason why, as a sentence for the people who run Postfly
         */
        record Blocked(String reason) implements Verdict {}

        /**
         * The host name has no address right now. That can pass.
         *
         * @param reason what happened, as a sentence for the people who run Postfly
         */
        record Unresolved(String reason) implements Verdict {}
    }

    private final boolean allowPrivate;
    private final Allowlist allowlist;
    private final HostResolver resolver;

    DestinationGuard(boolean allowPrivate, Allowlist allowlist, HostResolver resolver) {
        this.allowPrivate = allowPrivate;
        this.allowlist = allowlist;
        this.resolver = resolver;
    }

    /**
     * @param host the host of a destination's URL: a name or an IP address. An IPv6 address can be
     *     in brackets, as it is in a URL.
     */
    public Verdict check(String host) {
        String name = host == null ? "" : withoutBrackets(Allowlist.normalized(host));
        if (name.isEmpty()) {
            return new Verdict.Blocked("The destination has no host.");
        }
        Optional<InetAddress> literal = Cidr.address(name);
        List<InetAddress> addresses;
        if (literal.isPresent()) {
            addresses = List.of(literal.get());
        } else if (name.contains(":")) {
            return new Verdict.Blocked(name + " is not a valid IP address.");
        } else {
            try {
                addresses = resolver.resolve(name);
            } catch (UnknownHostException e) {
                addresses = List.of();
            }
            if (addresses.isEmpty()) {
                return new Verdict.Unresolved("The host name " + name + " could not be resolved.");
            }
        }
        if (!allowlist.isEmpty() && !allowlist.has(name, addresses)) {
            return new Verdict.Blocked(name + " is not in " + Allowlist.VARIABLE + ".");
        }
        for (InetAddress address : addresses) {
            AddressRules.Verdict verdict = AddressRules.classify(address);
            String subject =
                    literal.isPresent()
                            ? name + " is "
                            : name + " resolves to " + address.getHostAddress() + ", ";
            if (verdict.kind() == Kind.NEVER) {
                return new Verdict.Blocked(
                        subject + verdict.what() + ". Postfly never sends to such addresses.");
            }
            if (verdict.kind() == Kind.PRIVATE && !allowPrivate) {
                return new Verdict.Blocked(
                        subject
                                + verdict.what()
                                + ", and "
                                + ALLOW_PRIVATE_VARIABLE
                                + " is false.");
            }
        }
        return new Verdict.Allowed(addresses);
    }

    private static String withoutBrackets(String host) {
        return host.startsWith("[") && host.endsWith("]")
                ? host.substring(1, host.length() - 1)
                : host;
    }
}
