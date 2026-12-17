package org.postfly.ingest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.postfly.sources.Source;
import org.postfly.sources.verify.SignatureVerifier;
import org.postfly.sources.verify.WebhookRequest;

/** Works out the key by which a source recognizes a webhook it has already received. */
final class DedupeKeys {

    /**
     * Longer keys are replaced by their hash. A key can come from a request header, so its length
     * is up to the sender, and PostgreSQL cannot index values of any length.
     */
    static final int MAX_LENGTH = 200;

    /**
     * A key with this character is replaced by its hash too. It can come from the id in a JSON
     * body, which has a way to write the character, and PostgreSQL keeps no text that has it. The
     * webhook is stored all the same.
     */
    private static final char NUL = '\u0000';

    private DedupeKeys() {}

    /**
     * @return the key, or {@code null} if this webhook cannot be a duplicate: the source does not
     *     deduplicate, or the webhook lacks the id or header the source deduplicates by
     */
    static String compute(Source source, SignatureVerifier verifier, WebhookRequest request) {
        String key =
                switch (source.getDedupeMode()) {
                    case NONE -> null;
                    case PROVIDER_ID -> verifier.providerEventId(request).orElse(null);
                    case BODY_HASH -> sha256(request.body());
                    case HEADER ->
                            source.getDedupeHeader() == null
                                    ? null
                                    : request.header(source.getDedupeHeader()).orElse(null);
                };
        if (key == null || key.isBlank()) {
            return null;
        }
        key = key.strip();
        return key.length() <= MAX_LENGTH && key.indexOf(NUL) < 0
                ? key
                : "sha256:" + sha256(key.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
