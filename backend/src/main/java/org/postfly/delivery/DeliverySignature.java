package org.postfly.delivery;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import org.postfly.sources.verify.Hmac;

/**
 * Signs the requests that Postfly sends, so that a destination can tell them from requests that
 * someone else made up.
 *
 * <p>The signature is the value of the {@code Postfly-Signature} header. This is the one for the
 * body <code>{"type": "test"}</code> and the secret {@code s3cret}:
 *
 * <pre>
 * t=1700000000,v1=c66208fca7fcb1ff7c605499eaadd0f661865918ab0e7c40af8f9cc3b659e5d5
 * </pre>
 *
 * <p>{@code t} is the time of signing, in seconds since 1970. {@code v1} is the HMAC-SHA256, in
 * lower-case hex, of the time as it is written in the header, a dot, and the bytes of the body. The
 * time is signed too, so that a destination can refuse a request that was recorded and is sent
 * again later.
 */
final class DeliverySignature {

    private DeliverySignature() {}

    /**
     * @param secret the signing secret of the destination, which is the key of the HMAC
     * @param time the time of signing
     * @param body the body of the request, as it is sent
     */
    static String of(byte[] secret, Instant time, byte[] body) {
        String seconds = Long.toString(time.getEpochSecond());
        byte[] signed = (seconds + ".").getBytes(StandardCharsets.US_ASCII);
        byte[] mac = Hmac.compute(Hmac.Algorithm.SHA256, secret, signed, body);
        return "t=" + seconds + ",v1=" + HexFormat.of().formatHex(mac);
    }
}
