package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class NoneVerifierTests {

    private final NoneVerifier verifier = new NoneVerifier();

    @Test
    void isNamedNone() {
        assertThat(verifier.name()).isEqualTo("none");
    }

    @Test
    void acceptsEveryWebhookWithoutCallingItVerified() {
        WebhookRequest request = new WebhookRequest(List.of(), new byte[] {1, 2, 3});

        VerificationResult result = verifier.verify(request, null, null);

        assertThat(result.outcome()).isEqualTo(VerificationResult.Outcome.NOT_CHECKED);
        assertThat(result.accepted()).isTrue();
        assertThat(result.isVerified()).isFalse();
    }

    @Test
    void hasNoProviderEventId() {
        assertThat(verifier.providerEventId(new WebhookRequest(List.of(), new byte[0]))).isEmpty();
    }

    /** It checks no signature, so no header is the one that carries it. */
    @Test
    void namesNoHeaderThatCarriesASignature() {
        assertThat(verifier.signatureHeaders(null)).isEmpty();
        assertThat(verifier.signatureHeaders(JsonMapper.shared().readTree("{}"))).isEmpty();
    }
}
