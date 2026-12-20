package org.postfly.metrics;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The token that opens the metrics at {@code /actuator/prometheus}: {@value #VARIABLE}. A scraper
 * sends it as {@code Authorization: Bearer <token>}. Without a token, the metrics are closed to
 * everybody.
 *
 * <p>Only a hash of the token is kept, and a token that is sent is compared with it in constant
 * time. Neither {@link #toString()} nor a message gives out the token.
 */
public final class MetricsToken {

    /** The environment variable of the token. */
    public static final String VARIABLE = "POSTFLY_METRICS_TOKEN";

    /** The shortest token that is taken, in characters. */
    public static final int SHORTEST = 32;

    /** As an API key is sent: the scheme in any case, then one or more spaces. */
    private static final Pattern BEARER =
            Pattern.compile("Bearer +(.+)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final MetricsToken NONE = new MetricsToken(null);

    private final byte[] hash;

    private MetricsToken(byte[] hash) {
        this.hash = hash;
    }

    /**
     * Reads the setting. Empty means that there is no token.
     *
     * @throws InvalidMetricsTokenException if the setting cannot be a token. The message does not
     *     repeat it.
     */
    public static MetricsToken parse(String setting) {
        if (setting == null || setting.isEmpty()) {
            return NONE;
        }
        // What a header can carry as it is: a token that a proxy or a client could change on the
        // way, or that a scraper's settings cannot hold, would open nothing.
        if (!setting.chars().allMatch(c -> c > ' ' && c < 0x7F)) {
            throw new InvalidMetricsTokenException(
                    VARIABLE
                            + " can have letters, digits and punctuation only: no spaces, no line"
                            + " breaks and no other characters.");
        }
        if (setting.length() < SHORTEST) {
            throw new InvalidMetricsTokenException(
                    VARIABLE + " must have at least " + SHORTEST + " characters.");
        }
        return new MetricsToken(sha256(setting));
    }

    /** Whether there is a token, so that the metrics are open to it. */
    public boolean isSet() {
        return hash != null;
    }

    /**
     * Whether a request with this {@code Authorization} header may read the metrics.
     *
     * @param authorization the value of the header, or {@code null} if the request has none
     */
    public boolean opens(String authorization) {
        if (hash == null || authorization == null) {
            return false;
        }
        Matcher bearer = BEARER.matcher(authorization.strip());
        return bearer.matches() && MessageDigest.isEqual(hash, sha256(bearer.group(1)));
    }

    @Override
    public String toString() {
        return isSet() ? "MetricsToken[set]" : "MetricsToken[not set]";
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime has SHA-256", e);
        }
    }
}
