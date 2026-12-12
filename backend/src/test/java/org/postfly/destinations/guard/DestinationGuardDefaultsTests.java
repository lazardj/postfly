package org.postfly.destinations.guard;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.destinations.guard.DestinationGuard.Verdict;
import org.springframework.beans.factory.annotation.Autowired;

/** The guard as the application builds it when no setting says otherwise. */
@IntegrationTest
class DestinationGuardDefaultsTests {

    @Autowired private DestinationGuard guard;

    @Test
    void privateDestinationsAreAllowed() {
        assertThat(guard.check("127.0.0.1")).isInstanceOf(Verdict.Allowed.class);
        assertThat(guard.check("10.0.0.5")).isInstanceOf(Verdict.Allowed.class);
        assertThat(guard.check("localhost")).isInstanceOf(Verdict.Allowed.class);
    }

    @Test
    void publicDestinationsAreNotLimitedByAnAllowlist() {
        assertThat(guard.check("93.184.216.34")).isInstanceOf(Verdict.Allowed.class);
    }

    @Test
    void cloudInstanceServicesAreBlocked() {
        assertThat(guard.check("169.254.169.254")).isInstanceOf(Verdict.Blocked.class);
        assertThat(guard.check("[fd00:ec2::254]")).isInstanceOf(Verdict.Blocked.class);
    }
}
