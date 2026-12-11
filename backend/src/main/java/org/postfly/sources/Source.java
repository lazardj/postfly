package org.postfly.sources;

import java.time.Instant;
import java.util.UUID;
import org.postfly.crypto.EncryptedValue;
import tools.jackson.databind.JsonNode;

/**
 * An inbound endpoint. Webhooks sent to {@code /in/{slug}} belong to this source.
 *
 * @param verifier the name of the signature verifier: {@code none}, {@code hmac}, {@code github},
 *     {@code stripe}
 * @param verifierConfig the verifier's non-secret options, as a JSON object
 * @param secret the encrypted signing secret, or {@code null} if the source has none
 * @param dedupeHeader the header to read when {@code dedupeMode} is {@link DedupeMode#HEADER},
 *     otherwise {@code null}
 */
public record Source(
        UUID id,
        String slug,
        String name,
        String verifier,
        JsonNode verifierConfig,
        EncryptedValue secret,
        DedupeMode dedupeMode,
        String dedupeHeader,
        boolean enabled,
        Instant createdAt,
        Instant updatedAt) {}
