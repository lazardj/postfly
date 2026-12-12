package org.postfly.destinations.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;

class HostResolverTests {

    @Test
    void systemLookupGivesTheAddressesOfAName() throws UnknownHostException {
        assertThat(HostResolver.system().resolve("localhost"))
                .isNotEmpty()
                .allMatch(InetAddress::isLoopbackAddress);
    }
}
