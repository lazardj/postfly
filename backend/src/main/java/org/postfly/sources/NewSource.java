package org.postfly.sources;

import org.postfly.crypto.EncryptedValue;
import tools.jackson.databind.JsonNode;

/** The values for a source that does not exist yet. See {@link Source} for the fields. */
public record NewSource(
        String slug,
        String name,
        String verifier,
        JsonNode verifierConfig,
        EncryptedValue secret,
        DedupeMode dedupeMode,
        String dedupeHeader,
        boolean enabled) {}
