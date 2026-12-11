package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.springframework.beans.factory.annotation.Autowired;

@IntegrationTest
class VerifierRegistryIntegrationTests {

    @Autowired private VerifierRegistry registry;

    /** A verifier only has to be a Spring component to be picked up. */
    @Test
    void applicationRegistersTheBuiltInVerifiers() {
        assertThat(registry.names()).contains("none", "hmac", "github", "stripe");
    }
}
