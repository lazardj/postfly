package org.postfly.sources;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.postfly.common.ApiError;
import org.postfly.common.ApiException;
import org.postfly.common.Header;
import org.postfly.common.InvalidInputException;
import org.postfly.common.JsonFields;
import org.postfly.common.Names;
import org.postfly.crypto.DecryptionException;
import org.postfly.crypto.SecretCipher;
import org.postfly.sources.verify.InvalidVerifierConfigException;
import org.postfly.sources.verify.SignatureVerifier;
import org.postfly.sources.verify.VerifierRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Creates, changes and deletes sources. Everything a source is saved with is checked here first, so
 * that a mistake shows when the source is saved, and not as webhooks that are rejected later.
 *
 * <p>A source is created and changed by the fields that a request names:
 *
 * <ul>
 *   <li>A change leaves alone what it does not name. It takes away what it names as {@code null}:
 *       the secret, the dedupe header, the options of the verifier. The other fields cannot be
 *       {@code null}.
 *   <li>The options belong to their verifier. A change to another verifier starts with no options,
 *       unless it names them.
 *   <li>The dedupe header belongs to the dedupe mode {@code header}. A change to another mode takes
 *       it away.
 *   <li>The secret stays until it is replaced or taken away, also when the verifier changes.
 * </ul>
 *
 * <p>The log names a source by its id only. Its slug is all that protects a source without
 * signature verification.
 */
@Service
public class SourceService {

    /** The code of the answer to a slug that another source has. */
    public static final String SLUG_TAKEN = "slug_taken";

    static final String SLUG = "slug";
    static final String NAME = "name";
    static final String VERIFIER = "verifier";
    static final String VERIFIER_CONFIG = "verifierConfig";
    static final String SECRET = SourceSecret.FIELD;
    static final String DEDUPE_MODE = "dedupeMode";
    static final String DEDUPE_HEADER = "dedupeHeader";
    static final String ENABLED = "enabled";

    /** The fields that a request can name. */
    public static final Set<String> FIELDS =
            Set.of(
                    SLUG,
                    NAME,
                    VERIFIER,
                    VERIFIER_CONFIG,
                    SECRET,
                    DEDUPE_MODE,
                    DEDUPE_HEADER,
                    ENABLED);

    static final String SLUG_TAKEN_MESSAGE = "Another source has this slug.";

    private static final String GIVE_A_NAME = "Give the source a name.";

    /** Two random slugs are never the same, for all that matters. This many tries are plenty. */
    static final int SLUG_TRIES = 3;

    /** What PostgreSQL calls a value that a unique column already has. */
    private static final String UNIQUE_VIOLATION = "23505";

    private static final Logger log = LoggerFactory.getLogger(SourceService.class);

    private final SourceRepository sources;
    private final VerifierRegistry verifiers;
    private final SlugGenerator slugs;
    private final SecretCipher cipher;
    private final TransactionTemplate transaction;

    SourceService(
            SourceRepository sources,
            VerifierRegistry verifiers,
            SlugGenerator slugs,
            SecretCipher cipher,
            TransactionTemplate transaction) {
        this.sources = sources;
        this.verifiers = verifiers;
        this.slugs = slugs;
        this.cipher = cipher;
        this.transaction = transaction;
    }

    /**
     * A source with the secret that was just made for it.
     *
     * @param secret the secret itself. It is given out this once.
     */
    public record WithNewSecret(Source source, String secret) {

        /** Without the secret, so that it cannot get into a log by accident. */
        @Override
        public String toString() {
            return "WithNewSecret[source=%s, secret=(not shown)]".formatted(source.getId());
        }
    }

    /**
     * The headers that carry the signature of a webhook of this source, by its verifier and its
     * options as they are now. The API leaves their values out of what it shows of an event.
     *
     * @return the names, or none if the source checks no signature or is gone
     */
    public List<String> signatureHeadersOf(UUID sourceId) {
        return sources.findById(sourceId)
                .flatMap(source ->
                        verifiers
                                .find(source.getVerifier())
                                .map(verifier ->
                                        verifier.signatureHeaders(source.getVerifierConfig())))
                .orElse(List.of());
    }

    /**
     * Creates a source. A field that is left out, or sent as {@code null}, gets what a new source
     * starts with: a random slug, no options, no secret, the dedupe mode {@code provider_id},
     * enabled. The name and the verifier have to be given.
     *
     * @throws InvalidInputException if a value cannot be used. Nothing is stored then.
     * @throws ApiException if another source has the slug
     */
    public Source create(JsonFields sent) {
        JsonFields fields = sent.withoutNulls();
        if (!fields.has(NAME)) {
            throw new InvalidInputException(NAME, GIVE_A_NAME);
        }
        if (!fields.has(VERIFIER)) {
            throw new InvalidInputException(VERIFIER, nameAVerifier());
        }
        boolean ownSlug = fields.has(SLUG);
        for (int attempt = 1; ; attempt++) {
            // A new one at every try: one that could not be saved cannot be saved again.
            Source source = new Source(ownSlug ? null : slugs.generate(), null, null);
            apply(fields, source);
            try {
                Source created = sources.saveAndFlush(source);
                log.info("A source was created (id {})", created.getId());
                return created;
            } catch (DataIntegrityViolationException e) {
                if (!isATakenSlug(e)) {
                    throw e;
                }
                if (ownSlug) {
                    throw slugTaken();
                }
                if (attempt == SLUG_TRIES) {
                    throw e;
                }
            }
        }
    }

    /**
     * Changes what the request names, and leaves the rest of the source as it is.
     *
     * @return the changed source, or empty if there is no source with this id
     * @throws InvalidInputException if a value cannot be used, or if what the source would be does
     *     not fit together. Nothing is changed then.
     * @throws ApiException if another source has the slug
     */
    public Optional<Source> update(UUID id, JsonFields fields) {
        Optional<Source> changed;
        try {
            changed =
                    transaction.execute(tx ->
                            sources.lockById(id)
                                    .map(source -> {
                                        apply(fields, source);
                                        return sources.saveAndFlush(source);
                                    }));
        } catch (DataIntegrityViolationException e) {
            if (isATakenSlug(e)) {
                throw slugTaken();
            }
            throw e;
        }
        if (changed.isPresent() && !fields.names().isEmpty()) {
            // Which fields, but not what they are now: one of them can be the secret.
            log.info("A source was changed (id {}): {}", id, String.join(", ", fields.names()));
        }
        return changed;
    }

    /**
     * Replaces the secret of a source by a new random one.
     *
     * @return the source with its new secret, or empty if there is no source with this id
     */
    public Optional<WithNewSecret> rotateSecret(UUID id) {
        Optional<WithNewSecret> rotated =
                transaction.execute(tx ->
                        sources.lockById(id)
                                .map(source -> {
                                    String secret = SourceSecret.create();
                                    source.setSecret(cipher.encrypt(secret));
                                    return new WithNewSecret(sources.saveAndFlush(source), secret);
                                }));
        if (rotated.isPresent()) {
            log.info("A source got a new secret (id {})", id);
        }
        return rotated;
    }

    /**
     * Deletes a source with its connections, its events and their deliveries.
     *
     * @return whether there was a source with this id
     */
    public boolean delete(UUID id) {
        boolean deleted = sources.deleteWithId(id) > 0;
        if (deleted) {
            log.info("A source was deleted, with its connections and events (id {})", id);
        }
        return deleted;
    }

    public Optional<Source> find(UUID id) {
        return Optional.ofNullable(id).flatMap(sources::findById);
    }

    /** All sources, oldest first. */
    public List<Source> list() {
        return sources.findAllByOrderById();
    }

    /**
     * The end of the source's secret, to recognize the secret by.
     *
     * @return the end, or {@code null}: the source has no secret, or one that is too short to show
     *     a part of, or one that cannot be read because it was encrypted with another key
     */
    public String secretHint(Source source) {
        if (source.getSecret() == null) {
            return null;
        }
        try {
            return SourceSecret.hintOf(cipher.decryptToString(source.getSecret()));
        } catch (DecryptionException e) {
            return null;
        }
    }

    /**
     * Makes the source what the fields say, and checks that it fits together.
     *
     * @param source a source as it is stored, or a new one that has nothing yet but what every
     *     source starts with
     */
    private void apply(JsonFields fields, Source source) {
        if (fields.has(NAME)) {
            source.rename(Names.checked(NAME, fields.text(NAME), GIVE_A_NAME));
        }
        if (fields.has(SLUG)) {
            String slug = fields.text(SLUG);
            if (!SourceSlug.isValid(slug)) {
                throw new InvalidInputException(
                        SLUG,
                        "A slug has %d to %d characters: lowercase letters, digits and hyphens."
                                .formatted(SourceSlug.MIN_LENGTH, SourceSlug.MAX_LENGTH));
            }
            source.setSlug(slug);
        }
        if (fields.has(ENABLED)) {
            Boolean enabled = fields.truth(ENABLED);
            if (enabled == null) {
                throw new InvalidInputException(
                        ENABLED, "The value of %s must be true or false.".formatted(ENABLED));
            }
            source.setEnabled(enabled);
        }
        applyVerifier(fields, source);
        applyDedupe(fields, source);
        if (fields.has(SECRET)) {
            String secret = fields.text(SECRET);
            source.setSecret(secret == null ? null : cipher.encrypt(SourceSecret.checked(secret)));
        }
    }

    private void applyVerifier(JsonFields fields, Source source) {
        boolean another = false;
        if (fields.has(VERIFIER)) {
            String name = fields.text(VERIFIER);
            if (verifiers.find(name).isEmpty()) {
                throw new InvalidInputException(
                        VERIFIER,
                        name == null
                                ? nameAVerifier()
                                : "There is no verifier with this name. There are: %s."
                                        .formatted(verifierNames()));
            }
            another = !name.equals(source.getVerifier());
            source.setVerifier(name);
        }
        if (!another && !fields.has(VERIFIER_CONFIG)) {
            return;
        }
        JsonNode given = fields.object(VERIFIER_CONFIG);
        JsonNode config = given == null ? JsonNodeFactory.instance.objectNode() : given;
        SignatureVerifier verifier =
                verifiers
                        .find(source.getVerifier())
                        .orElseThrow(() ->
                                new InvalidInputException(
                                        VERIFIER,
                                        "The source has a verifier that this Postfly does not"
                                                + " have. Give it one of these: %s."
                                                        .formatted(verifierNames())));
        try {
            verifier.checkConfig(config);
        } catch (InvalidVerifierConfigException e) {
            throw new InvalidInputException(VERIFIER_CONFIG, e.getMessage());
        }
        source.setVerifierConfig(config);
    }

    private static void applyDedupe(JsonFields fields, Source source) {
        DedupeMode mode =
                fields.has(DEDUPE_MODE)
                        ? dedupeMode(fields.text(DEDUPE_MODE))
                        : source.getDedupeMode();
        String header;
        if (fields.has(DEDUPE_HEADER)) {
            header = fields.text(DEDUPE_HEADER);
            if (header != null && mode != DedupeMode.HEADER) {
                throw new InvalidInputException(
                        DEDUPE_HEADER,
                        "A source has a dedupeHeader only with the dedupeMode header.");
            }
        } else {
            header = mode == DedupeMode.HEADER ? source.getDedupeHeader() : null;
        }
        if (mode == DedupeMode.HEADER && header == null) {
            throw new InvalidInputException(
                    DEDUPE_HEADER,
                    "Name the header in dedupeHeader. With the dedupeMode header, the source tells"
                            + " webhooks apart by it.");
        }
        if (header != null && !Header.isName(header)) {
            throw new InvalidInputException(
                    DEDUPE_HEADER,
                    "The value of dedupeHeader must be the name of an HTTP header, such as"
                            + " X-Request-Id.");
        }
        source.setDedupeMode(mode);
        source.setDedupeHeader(header);
    }

    private static DedupeMode dedupeMode(String value) {
        for (DedupeMode mode : DedupeMode.values()) {
            if (mode.dbValue().equals(value)) {
                return mode;
            }
        }
        throw new InvalidInputException(
                DEDUPE_MODE,
                "The value of %s must be one of: %s."
                        .formatted(
                                DEDUPE_MODE,
                                Arrays.stream(DedupeMode.values())
                                        .map(DedupeMode::dbValue)
                                        .collect(Collectors.joining(", "))));
    }

    private String nameAVerifier() {
        return "Name the verifier of the source. There are: %s.".formatted(verifierNames());
    }

    private String verifierNames() {
        return String.join(", ", new TreeSet<>(verifiers.names()));
    }

    private static ApiException slugTaken() {
        return new ApiException(
                HttpStatus.CONFLICT, SLUG_TAKEN, SLUG_TAKEN_MESSAGE, Map.of(ApiError.FIELD, SLUG));
    }

    /**
     * Whether the source could not be saved because another one has its slug. The slug is the only
     * value of a source that must be unique and that someone can choose.
     */
    private static boolean isATakenSlug(DataIntegrityViolationException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                return UNIQUE_VIOLATION.equals(sql.getSQLState());
            }
        }
        return false;
    }
}
