package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.postfly.ApiGuide;
import org.postfly.IntegrationTest;
import org.postfly.common.Header;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class VerifierRegistryIntegrationTests {

    /** Options that a verifier needs before it can name the header of its signature. */
    private static final Map<String, String> OPTIONS =
            Map.of("hmac", "{\"header\": \"X-Signature\"}");

    @Autowired private VerifierRegistry registry;

    /** A verifier only has to be a Spring component to be picked up. */
    @Test
    void applicationRegistersTheBuiltInVerifiers() {
        assertThat(registry.names()).contains("none", "hmac", "github", "stripe");
    }

    /** A new verifier is one more value that a field of the API takes, so the guide names it. */
    @Test
    void guideOfTheApiHasEveryVerifier() {
        assumeTrue(ApiGuide.read().isPresent(), "docs/api.md is not next to the backend folder");
        ApiGuide guide = ApiGuide.read().orElseThrow();

        assertThat(guide.table("### Verifiers").keySet())
                .containsExactlyInAnyOrderElementsOf(registry.names());
        String field = guide.meanings("### The fields of a source").get("verifier");
        for (String name : registry.names()) {
            assertThat(field).contains("`" + name + "`");
        }
    }

    /**
     * The API leaves the value of these headers out for the events of a source. A verifier that
     * names none has its signatures shown, so every one that the application has is asked here.
     */
    @Test
    void everyVerifierThatChecksASignatureNamesTheHeadersThatCarryIt() {
        for (String name : registry.names()) {
            SignatureVerifier verifier = registry.find(name).orElseThrow();
            JsonNode options = JsonMapper.shared().readTree(OPTIONS.getOrDefault(name, "{}"));

            List<String> headers = verifier.signatureHeaders(options);

            if (name.equals("none")) {
                assertThat(headers).as(name).isEmpty();
            } else {
                assertThat(headers).as(name).isNotEmpty().allMatch(Header::isName);
            }
        }
    }
}
