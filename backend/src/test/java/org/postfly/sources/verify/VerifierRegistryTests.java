package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class VerifierRegistryTests {

    private final SignatureVerifier none = new NoneVerifier();
    private final SignatureVerifier hmac = new HmacVerifier();

    @Test
    void findsAVerifierByName() {
        VerifierRegistry registry = new VerifierRegistry(List.of(none, hmac));

        assertThat(registry.find("none")).containsSame(none);
        assertThat(registry.find("hmac")).containsSame(hmac);
        assertThat(registry.names()).containsExactlyInAnyOrder("none", "hmac");
    }

    @Test
    void findsNothingForAnUnknownOrMissingName() {
        VerifierRegistry registry = new VerifierRegistry(List.of(none, hmac));

        assertThat(registry.find("stripe")).isEmpty();
        assertThat(registry.find("HMAC")).as("names are case-sensitive").isEmpty();
        assertThat(registry.find(null)).isEmpty();
    }

    @Test
    void refusesTwoVerifiersWithTheSameName() {
        SignatureVerifier duplicate =
                new SignatureVerifier() {
                    @Override
                    public String name() {
                        return "hmac";
                    }

                    @Override
                    public VerificationResult verify(
                            WebhookRequest request, byte[] secret, JsonNode config) {
                        return VerificationResult.verified();
                    }
                };

        assertThatThrownBy(() -> new VerifierRegistry(List.of(hmac, duplicate)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Two verifiers are named \"hmac\"");
    }
}
