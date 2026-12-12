package org.postfly.destinations.guard;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

/** Looks up the IP addresses of a host name. */
@FunctionalInterface
public interface HostResolver {

    /**
     * @return every address of the host, at least one
     * @throws UnknownHostException if the name has no address, or the lookup fails
     */
    List<InetAddress> resolve(String host) throws UnknownHostException;

    /** The lookup of the operating system, through the JVM. */
    static HostResolver system() {
        return host -> List.of(InetAddress.getAllByName(host));
    }
}
