package org.postfly.destinations;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.postfly.common.ApiError;
import org.postfly.common.ApiException;
import org.postfly.common.EnteredSecret;
import org.postfly.common.InvalidInputException;
import org.postfly.common.JsonFields;
import org.postfly.common.Names;
import org.postfly.crypto.DecryptionException;
import org.postfly.crypto.SecretCipher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Creates, changes and deletes destinations. Everything a destination is saved with is checked here
 * first, so that a mistake shows when the destination is saved, and not as deliveries that fail
 * later.
 *
 * <p>A destination is created and changed by the fields that a request names:
 *
 * <ul>
 *   <li>A change leaves alone what it does not name. It takes away what it names as {@code null}:
 *       the signing secret, the headers. The other fields cannot be {@code null}.
 *   <li>The headers are changed one by one, see {@link DestinationHeaders#with}: no answer shows
 *       their values, so nobody could send them all again to change one.
 * </ul>
 *
 * <p>Whether Postfly may send to the URL is not checked here. That depends on the addresses that
 * the host has when a request is sent, and it is decided then, for every request.
 *
 * <p>The log names a destination by its id only. Its URL can have a token in it.
 */
@Service
public class DestinationService {

    /** The code of the answer to deleting a destination that a connection uses. */
    public static final String IN_USE = "destination_in_use";

    /** The code of the answer to changing headers that cannot be read. */
    public static final String HEADERS_UNREADABLE = "headers_unreadable";

    static final String NAME = "name";
    static final String URL = "url";
    static final String HEADERS = DestinationHeaders.FIELD;
    static final String SIGNING_SECRET = "signingSecret";
    static final String TIMEOUT_MS = "timeoutMs";
    static final String MAX_CONCURRENCY = "maxConcurrency";
    static final String PAUSED = "paused";

    /** The fields that a request can name. */
    public static final Set<String> FIELDS =
            Set.of(NAME, URL, HEADERS, SIGNING_SECRET, TIMEOUT_MS, MAX_CONCURRENCY, PAUSED);

    /** The longest URL that can be entered, in characters. */
    static final int URL_MAX = 2000;

    /** The shortest and the longest time that an attempt may be given, in milliseconds. */
    static final int TIMEOUT_MS_MIN = 100;

    static final int TIMEOUT_MS_MAX = 60_000;

    /** The most deliveries that may be under way to one destination at once. */
    static final int MAX_CONCURRENCY_MAX = 1000;

    static final String NO_SUCH_DESTINATION_MESSAGE = "There is no destination with this id.";
    static final String IN_USE_MESSAGE =
            "A connection still uses this destination. Delete its connections first.";
    static final String HEADERS_UNREADABLE_MESSAGE =
            "The headers of this destination cannot be read, so they cannot be changed one by one."
                    + " They were stored with another POSTFLY_ENCRYPTION_KEY, or they were changed"
                    + " in the database. Send null for headers to take them all away, and set"
                    + " them again after that.";

    private static final String GIVE_A_NAME = "Give the destination a name.";
    private static final String GIVE_A_URL =
            "Give the destination a URL, such as https://example.com/webhooks.";

    /** What PostgreSQL calls a row that cannot go because another row points to it. */
    private static final Set<String> STILL_REFERENCED = Set.of("23001", "23503");

    private static final Logger log = LoggerFactory.getLogger(DestinationService.class);

    private final DestinationRepository destinations;
    private final DestinationSender sender;
    private final SecretCipher cipher;
    private final TransactionTemplate transaction;

    DestinationService(
            DestinationRepository destinations,
            DestinationSender sender,
            SecretCipher cipher,
            TransactionTemplate transaction) {
        this.destinations = destinations;
        this.sender = sender;
        this.cipher = cipher;
        this.transaction = transaction;
    }

    /**
     * Creates a destination. A field that is left out, or sent as {@code null}, gets what a new
     * destination starts with: no headers, no signing secret, 10 seconds for an attempt, 5
     * deliveries at once, not paused. The name and the URL have to be given.
     *
     * @throws InvalidInputException if a value cannot be used. Nothing is stored then.
     */
    public Destination create(JsonFields sent) {
        JsonFields fields = sent.withoutNulls();
        if (!fields.has(NAME)) {
            throw new InvalidInputException(NAME, GIVE_A_NAME);
        }
        if (!fields.has(URL)) {
            throw new InvalidInputException(URL, GIVE_A_URL);
        }
        Destination destination = new Destination(null, null);
        apply(fields, destination);
        Destination created = destinations.saveAndFlush(destination);
        log.info("A destination was created (id {})", created.getId());
        return created;
    }

    /**
     * Changes what the request names, and leaves the rest of the destination as it is. Deliveries
     * that are sent from then on go by the changed settings.
     *
     * @return the changed destination, or empty if there is no destination with this id
     * @throws InvalidInputException if a value cannot be used. Nothing is changed then.
     * @throws ApiException if the request changes single headers, and the headers that the
     *     destination has cannot be read
     */
    public Optional<Destination> update(UUID id, JsonFields fields) {
        Optional<Destination> changed =
                transaction.execute(tx ->
                        destinations
                                .lockById(id)
                                .map(destination -> {
                                    apply(fields, destination);
                                    return destinations.saveAndFlush(destination);
                                }));
        if (changed.isPresent() && !fields.names().isEmpty()) {
            // Which fields, but not what they are now: they can be secrets.
            log.info(
                    "A destination was changed (id {}): {}", id, String.join(", ", fields.names()));
        }
        return changed;
    }

    /**
     * Pauses a destination, or resumes it. Nothing is sent to a paused destination: its deliveries
     * wait in the queue, and they are due when it is resumed. A request that is under way when the
     * destination is paused is finished.
     *
     * @return the destination, or empty if there is no destination with this id
     */
    public Optional<Destination> setPaused(UUID id, boolean paused) {
        boolean[] changed = new boolean[1];
        Optional<Destination> destination =
                transaction.execute(tx ->
                        destinations
                                .lockById(id)
                                .map(found -> {
                                    changed[0] = found.isPaused() != paused;
                                    found.setPaused(paused);
                                    return destinations.saveAndFlush(found);
                                }));
        if (changed[0]) {
            log.info("A destination was {} (id {})", paused ? "paused" : "resumed", id);
        }
        return destination;
    }

    /**
     * Deletes a destination that no connection uses.
     *
     * @return whether there was a destination with this id
     * @throws ApiException if a connection uses the destination. Nothing is deleted then.
     */
    public boolean delete(UUID id) {
        boolean deleted;
        try {
            deleted = destinations.deleteWithId(id) > 0;
        } catch (DataIntegrityViolationException e) {
            if (isStillReferenced(e)) {
                throw new ApiException(HttpStatus.CONFLICT, IN_USE, IN_USE_MESSAGE);
            }
            throw e;
        }
        if (deleted) {
            log.info("A destination was deleted (id {})", id);
        }
        return deleted;
    }

    public Optional<Destination> find(UUID id) {
        return Optional.ofNullable(id).flatMap(destinations::findById);
    }

    /** All destinations, oldest first. */
    public List<Destination> list() {
        return destinations.findAllByOrderById();
    }

    /**
     * Sends a test request to the destination, also when it is paused.
     *
     * @return what came of it, or empty if there is no destination with this id
     */
    public Optional<TestResult> test(UUID id) {
        // Read without a transaction: the request is sent while no database connection is held.
        Optional<TestResult> result = find(id).map(sender::sendTest);
        if (result.isPresent()) {
            log.info("A test request was sent to a destination (id {})", id);
        }
        return result;
    }

    /**
     * The names of the destination's own headers, in their order.
     *
     * @return the names, or {@code null} if the headers cannot be read: they were encrypted with
     *     another key, or they are not what Postfly stores
     */
    public List<String> headerNames(Destination destination) {
        if (destination.getHeaders() == null) {
            return List.of();
        }
        try {
            return DestinationHeaders.read(cipher.decrypt(destination.getHeaders())).names();
        } catch (DecryptionException | DestinationHeaders.Unreadable e) {
            return null;
        }
    }

    /**
     * The end of the destination's signing secret, to recognize the secret by.
     *
     * @return the end, or {@code null}: the destination has no secret, or one that is too short to
     *     show a part of, or one that cannot be read because it was encrypted with another key
     */
    public String signingSecretHint(Destination destination) {
        if (destination.getSigningSecret() == null) {
            return null;
        }
        try {
            return EnteredSecret.hintOf(cipher.decryptToString(destination.getSigningSecret()));
        } catch (DecryptionException e) {
            return null;
        }
    }

    /** The answer to an id that no destination has. */
    public static ApiException noSuchDestination() {
        return new ApiException(
                HttpStatus.NOT_FOUND, ApiError.NOT_FOUND, NO_SUCH_DESTINATION_MESSAGE);
    }

    /**
     * Makes the destination what the fields say.
     *
     * @param destination a destination as it is stored, or a new one that has nothing yet but what
     *     every destination starts with
     */
    private void apply(JsonFields fields, Destination destination) {
        if (fields.has(NAME)) {
            destination.rename(Names.checked(NAME, fields.text(NAME), GIVE_A_NAME));
        }
        if (fields.has(URL)) {
            destination.setUrl(checkedUrl(fields.text(URL)));
        }
        if (fields.has(TIMEOUT_MS)) {
            destination.setTimeoutMs(number(fields, TIMEOUT_MS, TIMEOUT_MS_MIN, TIMEOUT_MS_MAX));
        }
        if (fields.has(MAX_CONCURRENCY)) {
            destination.setMaxConcurrency(number(fields, MAX_CONCURRENCY, 1, MAX_CONCURRENCY_MAX));
        }
        if (fields.has(PAUSED)) {
            Boolean paused = fields.truth(PAUSED);
            if (paused == null) {
                throw new InvalidInputException(
                        PAUSED, "The value of %s must be true or false.".formatted(PAUSED));
            }
            destination.setPaused(paused);
        }
        if (fields.has(SIGNING_SECRET)) {
            String secret = fields.text(SIGNING_SECRET);
            destination.setSigningSecret(
                    secret == null
                            ? null
                            : cipher.encrypt(
                                    EnteredSecret.checked(
                                            SIGNING_SECRET,
                                            secret,
                                            "The signing secret cannot be empty. For a destination"
                                                    + " whose requests are not signed, send null"
                                                    + " or leave the field out.")));
        }
        applyHeaders(fields, destination);
    }

    private String checkedUrl(String entered) {
        String url = entered == null ? "" : entered.strip();
        if (url.isEmpty()) {
            throw new InvalidInputException(URL, GIVE_A_URL);
        }
        if (url.length() > URL_MAX) {
            throw new InvalidInputException(
                    URL, "The URL can have up to %d characters.".formatted(URL_MAX));
        }
        sender.problemWithUrl(url)
                .ifPresent(problem -> {
                    throw new InvalidInputException(URL, problem);
                });
        return url;
    }

    /** A number that the destination cannot be without. */
    private static int number(JsonFields fields, String field, int min, int max) {
        Integer number = fields.wholeNumber(field, min, max);
        if (number == null) {
            throw new InvalidInputException(
                    field,
                    "The value of %s must be a whole number from %d to %d."
                            .formatted(field, min, max));
        }
        return number;
    }

    private void applyHeaders(JsonFields fields, Destination destination) {
        if (!fields.has(HEADERS)) {
            return;
        }
        JsonNode change = fields.object(HEADERS);
        if (change == null) {
            destination.setHeaders(null);
            return;
        }
        if (change.isEmpty()) {
            return;
        }
        DestinationHeaders headers = headersOf(destination).with(change);
        if (headers.isEmpty()) {
            destination.setHeaders(null);
            return;
        }
        byte[] json = headers.toJson();
        sender.problemWithHeaders(json)
                .ifPresent(problem -> {
                    throw new InvalidInputException(HEADERS, problem);
                });
        destination.setHeaders(cipher.encrypt(json));
    }

    /** The headers that the destination has, to change some of them. */
    private DestinationHeaders headersOf(Destination destination) {
        if (destination.getHeaders() == null) {
            return DestinationHeaders.none();
        }
        try {
            return DestinationHeaders.read(cipher.decrypt(destination.getHeaders()));
        } catch (DecryptionException | DestinationHeaders.Unreadable e) {
            throw new ApiException(
                    HttpStatus.CONFLICT, HEADERS_UNREADABLE, HEADERS_UNREADABLE_MESSAGE);
        }
    }

    /** Whether the destination could not be deleted because a connection points to it. */
    private static boolean isStillReferenced(DataIntegrityViolationException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                return STILL_REFERENCED.contains(sql.getSQLState());
            }
        }
        return false;
    }
}
