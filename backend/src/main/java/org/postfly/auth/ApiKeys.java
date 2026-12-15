package org.postfly.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.postfly.common.InvalidInputException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates, finds and revokes API keys.
 *
 * <p>Nothing about a key is kept in memory: every request with a key asks the database. So a key
 * that is revoked lets nobody in from the next request on, at every instance.
 */
@Service
public class ApiKeys {

    /** The longest name that a key can have, in characters. */
    public static final int NAME_MAX = 100;

    /** The field of the name, as the API calls it. */
    static final String NAME = "name";

    /**
     * How far the noted time of the last use may fall behind. Noting every use would write to the
     * database for every request of a program.
     */
    static final Duration NOTED_EVERY = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(ApiKeys.class);

    private final ApiKeyRepository keys;
    private final UserRepository users;
    private final Clock clock;

    ApiKeys(ApiKeyRepository keys, UserRepository users, Clock clock) {
        this.keys = keys;
        this.users = users;
        this.clock = clock;
    }

    /**
     * A key that was just created.
     *
     * @param secret the key itself. It is not stored and cannot be had again.
     */
    public record Created(ApiKey key, String secret) {

        /** Without the key, so that it cannot get into a log by accident. */
        @Override
        public String toString() {
            return "Created[key=%s, secret=(not shown)]".formatted(key.getId());
        }
    }

    /**
     * @param name what to call the key
     * @param createdBy the id of the user who creates it
     * @throws InvalidInputException if the name cannot be used
     */
    @Transactional
    public Created create(String name, UUID createdBy) {
        String checked = checkName(name);
        String secret = ApiKeySecret.create();
        // To the microsecond, as the database keeps it: the answer to the request that creates
        // the key then names the same time as every answer after it.
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        ApiKey key =
                keys.save(
                        new ApiKey(
                                checked,
                                ApiKeySecret.prefixOf(secret),
                                ApiKeySecret.hash(secret),
                                users.getReferenceById(createdBy),
                                now));
        log.info("An API key was created: {} (id {})", key.getPrefix(), key.getId());
        return new Created(key, secret);
    }

    /** Every key, also the revoked ones, the newest first. */
    public List<ApiKey> list() {
        return keys.findAllByOrderByCreatedAtDescIdDesc();
    }

    /**
     * Whose key this is, if it is a key that has not been revoked.
     *
     * @param secret what a request sent as its key. It may be anything.
     */
    public Optional<ApiKeyHolder> find(String secret) {
        if (!ApiKeySecret.hasTheForm(secret)) {
            return Optional.empty();
        }
        ApiKey key = keys.findByKeyHash(ApiKeySecret.hash(secret)).orElse(null);
        if (key == null || key.isRevoked()) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Instant lastUsed = key.getLastUsedAt();
        if (lastUsed == null || !now.isBefore(lastUsed.plus(NOTED_EVERY))) {
            keys.noteUse(key.getId(), now);
        }
        return Optional.of(new ApiKeyHolder(key.getId(), key.getName()));
    }

    /**
     * Revokes the key with this id. Revoking a key twice is fine.
     *
     * @return whether there is such a key
     */
    public boolean revoke(UUID id) {
        if (keys.revoke(id, clock.instant()) == 1) {
            log.info("An API key was revoked (id {})", id);
            return true;
        }
        return keys.existsById(id);
    }

    /**
     * @return the name as it is stored: without the spaces around it
     */
    static String checkName(String name) {
        String stripped = name == null ? "" : name.strip();
        if (stripped.isEmpty()) {
            throw new InvalidInputException(NAME, "Give the API key a name.");
        }
        if (stripped.codePointCount(0, stripped.length()) > NAME_MAX) {
            throw new InvalidInputException(
                    NAME, "The name can have up to %d characters.".formatted(NAME_MAX));
        }
        if (stripped.codePoints().anyMatch(Character::isISOControl)) {
            throw new InvalidInputException(
                    NAME, "The name cannot have line breaks or other control characters.");
        }
        return stripped;
    }
}
