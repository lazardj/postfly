package org.postfly.sources.verify;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** For sources that do not verify signatures: every webhook is accepted, unchecked. */
@Component
class NoneVerifier implements SignatureVerifier {

    @Override
    public String name() {
        return "none";
    }

    @Override
    public VerificationResult verify(WebhookRequest request, byte[] secret, JsonNode config) {
        return VerificationResult.notChecked();
    }
}
