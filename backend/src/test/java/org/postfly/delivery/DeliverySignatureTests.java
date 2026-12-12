package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class DeliverySignatureTests {

    private static final byte[] SECRET = "s3cret".getBytes(StandardCharsets.UTF_8);
    private static final byte[] BODY = "{\"type\": \"test\"}".getBytes(StandardCharsets.UTF_8);
    private static final Instant TIME = Instant.ofEpochSecond(1_700_000_000);

    /**
     * The expected value was made with another tool:
     *
     * <pre>
     * printf '1700000000.{"type": "test"}' | openssl dgst -sha256 -hmac 's3cret'
     * </pre>
     */
    @Test
    void signatureIsTheHmacOfTheTimeADotAndTheBody() {
        String expected =
                "t=1700000000,v1=c66208fca7fcb1ff7c605499eaadd0f661865918ab0e7c40af8f9cc3b659e5d5";

        assertThat(DeliverySignature.of(SECRET, TIME, BODY)).isEqualTo(expected);
    }

    /** {@code printf '1700000000.' | openssl dgst -sha256 -hmac 's3cret'} */
    @Test
    void emptyBodyIsSignedToo() {
        String expected =
                "t=1700000000,v1=21948100f1d7a89f3338f6b1106fc4f7a702fbe1493b833a3382f80193bde3fe";

        assertThat(DeliverySignature.of(SECRET, TIME, new byte[0])).isEqualTo(expected);
    }

    @Test
    void timeIsSignedInWholeSeconds() {
        assertThat(DeliverySignature.of(SECRET, TIME.plusMillis(999), BODY))
                .isEqualTo(DeliverySignature.of(SECRET, TIME, BODY));
        assertThat(DeliverySignature.of(SECRET, TIME.plusSeconds(1), BODY))
                .startsWith("t=1700000001,v1=")
                .doesNotEndWith("b659e5d5");
    }

    @Test
    void everyByteOfTheBodyCounts() {
        byte[] body = {0, (byte) 0xff, '\r', '\n', (byte) 0xc3};
        byte[] other = {0, (byte) 0xff, '\r', '\n', (byte) 0xc4};

        assertThat(DeliverySignature.of(SECRET, TIME, body))
                .isNotEqualTo(DeliverySignature.of(SECRET, TIME, other));
    }

    @Test
    void anotherSecretGivesAnotherSignature() {
        byte[] other = "s3cres".getBytes(StandardCharsets.UTF_8);

        assertThat(DeliverySignature.of(other, TIME, BODY))
                .isNotEqualTo(DeliverySignature.of(SECRET, TIME, BODY));
    }
}
