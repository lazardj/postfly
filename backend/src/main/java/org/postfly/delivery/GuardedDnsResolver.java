package org.postfly.delivery;

import java.net.IDN;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.apache.hc.client5.http.DnsResolver;
import org.postfly.destinations.guard.DestinationGuard;
import org.postfly.destinations.guard.DestinationGuard.Verdict;

/**
 * The address lookup of the HTTP client, done by the {@link DestinationGuard}.
 *
 * <p>The client asks here for the addresses of a host whenever it opens a connection, also when the
 * host is written as an IP address. It gets only addresses that the guard has checked, and it
 * connects to those. So there is no second lookup between the check and the connection that could
 * give a different answer (DNS rebinding).
 */
final class GuardedDnsResolver implements DnsResolver {

    /** The guard does not let Postfly send to the host, or the host has no address right now. */
    static final class Refused extends UnknownHostException {

        private final boolean retryable;

        private Refused(String reason, boolean retryable) {
            super(reason);
            this.retryable = retryable;
        }

        /** Whether trying again can help: a name without an address may get one. */
        boolean retryable() {
            return retryable;
        }
    }

    /** The lookup took what was left of the attempt's time. */
    static final class TooLate extends UnknownHostException {

        private TooLate() {
            super("The time of the attempt was up when the host name had been looked up.");
        }
    }

    /**
     * Says whether the attempt that the calling thread is making has used up its time. The sender
     * sets it for every request.
     *
     * <p>A lookup cannot be cut short, so it can come back after the attempt was stopped. The
     * client would then still open a connection before it notices. No addresses are handed out in
     * that case, so that nothing happens for an attempt that is over.
     */
    static final ScopedValue<BooleanSupplier> TIME_IS_UP = ScopedValue.newInstance();

    private final DestinationGuard guard;

    GuardedDnsResolver(DestinationGuard guard) {
        this.guard = guard;
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] addresses =
                switch (guard.check(asWrittenInAUrl(host))) {
                    case Verdict.Allowed allowed -> allowed.addresses().toArray(InetAddress[]::new);
                    case Verdict.Blocked blocked -> throw new Refused(blocked.reason(), false);
                    case Verdict.Unresolved unresolved ->
                            throw new Refused(unresolved.reason(), true);
                };
        if (TIME_IS_UP.isBound() && TIME_IS_UP.get().getAsBoolean()) {
            throw new TooLate();
        }
        return addresses;
    }

    /**
     * The client calls this one. The interface has a default for it, which is spelled out here so
     * that nothing but the guard's addresses can come back.
     */
    @Override
    public List<InetSocketAddress> resolve(String host, int port) throws UnknownHostException {
        List<InetSocketAddress> addresses = new ArrayList<>();
        for (InetAddress address : resolve(host)) {
            addresses.add(new InetSocketAddress(address, port));
        }
        return addresses;
    }

    /**
     * The client hands over a name with letters beyond ASCII in those letters, also when the URL
     * has it in its ASCII form ({@code xn--...}). The guard, its allowlist and the lookup get the
     * ASCII form, which is the one that people write in settings and that name servers know.
     */
    private static String asWrittenInAUrl(String host) {
        try {
            return IDN.toASCII(host);
        } catch (IllegalArgumentException e) {
            // Not a name that can be looked up. The guard finds no address for it.
            return host;
        }
    }

    /** Only authentication schemes that Postfly does not use ask for this. No lookup is made. */
    @Override
    public String resolveCanonicalHostname(String host) {
        return host;
    }
}
