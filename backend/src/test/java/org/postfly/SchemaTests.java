package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * Checks the Flyway migrations against a real PostgreSQL: every table takes a row and gives it
 * back, and the constraints the application relies on behave as expected.
 *
 * <p>Each test runs in a transaction that is rolled back, so tests do not see each other's rows.
 */
@IntegrationTest
@Transactional
class SchemaTests {

    @Autowired private JdbcClient jdbc;

    @Autowired private Flyway flyway;

    @Test
    void migrationsAreApplied() {
        assertThat(flyway.info().applied()).isNotEmpty();
        assertThat(flyway.info().pending()).isEmpty();
    }

    @Test
    void createsEveryTable() {
        List<String> tables =
                jdbc.sql(
                                """
                                SELECT table_name FROM information_schema.tables
                                WHERE table_schema = 'public'
                                  AND table_name <> 'flyway_schema_history'
                                """)
                        .query(String.class)
                        .list();

        assertThat(tables)
                .containsExactlyInAnyOrder(
                        "instance_settings",
                        "users",
                        "sessions",
                        "sign_in_attempts",
                        "api_keys",
                        "sources",
                        "destinations",
                        "connections",
                        "events",
                        "deliveries",
                        "delivery_attempts");
    }

    @Test
    void roundTripsInstanceSettings() {
        jdbc.sql("INSERT INTO instance_settings (name, value) VALUES (?, ?)")
                .params("a_setting", "its value")
                .update();

        assertThat(
                        jdbc.sql("SELECT value FROM instance_settings WHERE name = ?")
                                .param("a_setting")
                                .query(String.class)
                                .single())
                .isEqualTo("its value");
    }

    @Test
    void instanceHasOneSettingOfAName() {
        jdbc.sql("INSERT INTO instance_settings (name, value) VALUES ('a_setting', 'first')")
                .update();

        assertThatThrownBy(() ->
                        jdbc.sql(
                                        "INSERT INTO instance_settings (name, value)"
                                                + " VALUES ('a_setting', 'second')")
                                .update())
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void roundTripsUsers() {
        UUID id =
                jdbc.sql("INSERT INTO users (email, password_hash) VALUES (?, ?) RETURNING id")
                        .params("admin@example.com", "hashed")
                        .query(UUID.class)
                        .single();

        Map<String, Object> row = row("users", id);
        assertThat(id.version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(row)
                .containsEntry("email", "admin@example.com")
                .containsEntry("password_hash", "hashed")
                .containsEntry("role", "admin");
        assertThat(timestamp(row, "created_at")).isCloseTo(Instant.now(), within(1, MINUTES));
    }

    @Test
    void roundTripsSessions() {
        UUID user =
                jdbc.sql("INSERT INTO users (email, password_hash) VALUES (?, ?) RETURNING id")
                        .params("admin@example.com", "hashed")
                        .query(UUID.class)
                        .single();
        UUID id =
                jdbc.sql(
                                """
                                INSERT INTO sessions
                                  (user_id, token_hash, created_at, last_seen_at, expires_at)
                                VALUES (?, ?, now(), now(), now() + interval '30 days')
                                RETURNING id
                                """)
                        .params(user, "hash-of-a-token")
                        .query(UUID.class)
                        .single();

        Map<String, Object> row = row("sessions", id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(row)
                .containsEntry("user_id", user)
                .containsEntry("token_hash", "hash-of-a-token");
        assertThat(timestamp(row, "created_at")).isCloseTo(Instant.now(), within(1, MINUTES));
        assertThat(timestamp(row, "last_seen_at")).isCloseTo(Instant.now(), within(1, MINUTES));
        assertThat(timestamp(row, "expires_at"))
                .isCloseTo(Instant.now().plus(30, ChronoUnit.DAYS), within(1, MINUTES));
    }

    /** A token is looked up by its hash, so two sessions must never share one. */
    @Test
    void twoSessionsCannotHaveTheSameToken() {
        UUID user =
                jdbc.sql("INSERT INTO users (email, password_hash) VALUES (?, ?) RETURNING id")
                        .params("admin@example.com", "hashed")
                        .query(UUID.class)
                        .single();
        String insert =
                """
                INSERT INTO sessions (user_id, token_hash, created_at, last_seen_at, expires_at)
                VALUES (?, 'the-same-hash', now(), now(), now())
                """;
        jdbc.sql(insert).params(user).update();

        assertThatThrownBy(() -> jdbc.sql(insert).params(user).update())
                .isInstanceOf(DuplicateKeyException.class);
    }

    /** Nobody stays signed in as a user who is gone. */
    @Test
    void sessionsOfAUserGoWithTheUser() {
        UUID user =
                jdbc.sql("INSERT INTO users (email, password_hash) VALUES (?, ?) RETURNING id")
                        .params("admin@example.com", "hashed")
                        .query(UUID.class)
                        .single();
        jdbc.sql(
                        """
                        INSERT INTO sessions
                          (user_id, token_hash, created_at, last_seen_at, expires_at)
                        VALUES (?, 'hash', now(), now(), now())
                        """)
                .params(user)
                .update();

        jdbc.sql("DELETE FROM users WHERE id = ?").params(user).update();

        assertThat(jdbc.sql("SELECT count(*) FROM sessions").query(Long.class).single()).isZero();
    }

    @Test
    void roundTripsSignInAttempts() {
        Instant at = Instant.parse("2026-03-01T10:00:00.123456Z");
        UUID id =
                jdbc.sql(
                                """
                                INSERT INTO sign_in_attempts (address, email_hash, attempted_at)
                                VALUES (?, ?, ?)
                                RETURNING id
                                """)
                        .params("2001:db8:1:2:0:0:0:0/64", "hash-of-an-address", Timestamp.from(at))
                        .query(UUID.class)
                        .single();

        Map<String, Object> row = row("sign_in_attempts", id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(row)
                .containsOnlyKeys("id", "address", "email_hash", "attempted_at")
                .containsEntry("address", "2001:db8:1:2:0:0:0:0/64")
                .containsEntry("email_hash", "hash-of-an-address");
        assertThat(timestamp(row, "attempted_at")).isEqualTo(at);
    }

    /** The counts look attempts up by their sender, and the clean-up by their time. */
    @Test
    void signInAttemptsAreIndexedByWhatTheyAreLookedUpBy() {
        List<String> indexes =
                jdbc.sql(
                                """
                                SELECT indexdef FROM pg_indexes
                                WHERE schemaname = 'public' AND tablename = 'sign_in_attempts'
                                """)
                        .query(String.class)
                        .list();

        assertThat(indexes)
                .anyMatch(index -> index.endsWith("(address, attempted_at)"))
                .anyMatch(index -> index.endsWith("(email_hash, attempted_at)"))
                .anyMatch(index -> index.endsWith("(attempted_at)"));
    }

    @Test
    void roundTripsApiKeys() {
        UUID user =
                jdbc.sql("INSERT INTO users (email, password_hash) VALUES (?, ?) RETURNING id")
                        .params("admin@example.com", "hashed")
                        .query(UUID.class)
                        .single();
        UUID id =
                jdbc.sql(
                                """
                                INSERT INTO api_keys (name, prefix, key_hash, created_by)
                                VALUES (?, ?, ?, ?) RETURNING id
                                """)
                        .params("ci", "pf_ab12cd34", "hashed", user)
                        .query(UUID.class)
                        .single();

        Map<String, Object> row = row("api_keys", id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(row)
                .containsEntry("name", "ci")
                .containsEntry("prefix", "pf_ab12cd34")
                .containsEntry("key_hash", "hashed")
                .containsEntry("created_by", user)
                .containsEntry("last_used_at", null)
                .containsEntry("revoked_at", null);
        assertThat(timestamp(row, "created_at")).isCloseTo(Instant.now(), within(1, MINUTES));
    }

    /** A request with a key looks its key up by the hash, and no two keys have the same one. */
    @Test
    void twoApiKeysCannotHaveTheSameHash() {
        jdbc.sql("INSERT INTO api_keys (name, prefix, key_hash) VALUES ('a', 'pf_a', 'same')")
                .update();

        assertThatThrownBy(() ->
                        jdbc.sql(
                                        "INSERT INTO api_keys (name, prefix, key_hash)"
                                                + " VALUES ('b', 'pf_b', 'same')")
                                .update())
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void apiKeyOutlivesTheUserWhoCreatedIt() {
        UUID user =
                jdbc.sql("INSERT INTO users (email, password_hash) VALUES (?, ?) RETURNING id")
                        .params("admin@example.com", "hashed")
                        .query(UUID.class)
                        .single();
        UUID id =
                jdbc.sql(
                                """
                                INSERT INTO api_keys (name, prefix, key_hash, created_by)
                                VALUES ('ci', 'pf_ab12cd34', 'hashed', ?) RETURNING id
                                """)
                        .param(user)
                        .query(UUID.class)
                        .single();

        jdbc.sql("DELETE FROM users WHERE id = ?").param(user).update();

        assertThat(row("api_keys", id)).containsEntry("created_by", null);
    }

    @Test
    void roundTripsSources() {
        byte[] secret = {1, 0, -1, 42};
        UUID id =
                jdbc.sql(
                                """
                                INSERT INTO sources (slug, name, verifier, secret_enc)
                                VALUES (?, ?, ?, ?) RETURNING id
                                """)
                        .params("stripe-live", "Stripe", "stripe", secret)
                        .query(UUID.class)
                        .single();

        Map<String, Object> row = row("sources", id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(row)
                .containsEntry("slug", "stripe-live")
                .containsEntry("name", "Stripe")
                .containsEntry("verifier", "stripe")
                .containsEntry("secret_enc", secret)
                .containsEntry("dedupe_mode", "provider_id")
                .containsEntry("dedupe_header", null)
                .containsEntry("enabled", true);
        assertThat(text("sources", "verifier_config", id)).isEqualTo("{}");
        assertThat(timestamp(row, "created_at")).isCloseTo(Instant.now(), within(1, MINUTES));
        assertThat(timestamp(row, "updated_at")).isCloseTo(Instant.now(), within(1, MINUTES));
    }

    @Test
    void roundTripsDestinations() {
        byte[] headers = {7, 7, 7};
        byte[] signingSecret = {9, 9};
        UUID id =
                jdbc.sql(
                                """
                                INSERT INTO destinations
                                  (name, url, headers_enc, signing_secret_enc)
                                VALUES (?, ?, ?, ?) RETURNING id
                                """)
                        .params("Billing", "https://billing.test/hooks", headers, signingSecret)
                        .query(UUID.class)
                        .single();

        Map<String, Object> row = row("destinations", id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(row)
                .containsEntry("name", "Billing")
                .containsEntry("url", "https://billing.test/hooks")
                .containsEntry("headers_enc", headers)
                .containsEntry("signing_secret_enc", signingSecret)
                .containsEntry("timeout_ms", 10000)
                .containsEntry("max_concurrency", 5)
                .containsEntry("paused", false);
        assertThat(timestamp(row, "created_at")).isCloseTo(Instant.now(), within(1, MINUTES));
        assertThat(timestamp(row, "updated_at")).isCloseTo(Instant.now(), within(1, MINUTES));
    }

    @Test
    void roundTripsConnections() {
        UUID source = insertSource("orders");
        UUID destination = insertDestination();
        UUID id =
                jdbc.sql(
                                """
                                INSERT INTO connections
                                  (source_id, destination_id, name, filter_rules, retry_policy)
                                VALUES (?, ?, ?, ?::jsonb, ?::jsonb) RETURNING id
                                """)
                        .params(
                                source,
                                destination,
                                "Orders to billing",
                                "[{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"paid\"}]",
                                "{\"maxAttempts\": 8}")
                        .query(UUID.class)
                        .single();

        Map<String, Object> row = row("connections", id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(row)
                .containsEntry("source_id", source)
                .containsEntry("destination_id", destination)
                .containsEntry("name", "Orders to billing")
                .containsEntry("enabled", true);
        assertThat(text("connections", "filter_rules", id))
                .isEqualTo("[{\"op\": \"eq\", \"path\": \"$.type\", \"value\": \"paid\"}]");
        assertThat(text("connections", "retry_policy", id)).isEqualTo("{\"maxAttempts\": 8}");
        assertThat(timestamp(row, "created_at")).isCloseTo(Instant.now(), within(1, MINUTES));
        assertThat(timestamp(row, "updated_at")).isCloseTo(Instant.now(), within(1, MINUTES));
    }

    @Test
    void roundTripsEventsWithExactBodyBytes() {
        UUID source = insertSource("orders");
        // Not valid UTF-8, with a zero byte and a trailing newline.
        byte[] body = {'{', '}', 0, (byte) 0xff, (byte) 0xfe, (byte) 0xc3, '\n'};
        String headers = "[[\"X-B\", \"2\"], [\"x-a\", \"1\"], [\"X-B\", \"3\"]]";
        UUID id =
                jdbc.sql(
                                """
                                INSERT INTO events
                                  (source_id, dedupe_key, method, path, query, headers, body,
                                   content_type, verified)
                                VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?) RETURNING id
                                """)
                        .params(
                                source,
                                "evt_1",
                                "POST",
                                "/in/orders",
                                "a=1&b=2",
                                headers,
                                body,
                                "application/json",
                                true)
                        .query(UUID.class)
                        .single();

        Map<String, Object> row = row("events", id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(row)
                .containsEntry("source_id", source)
                .containsEntry("dedupe_key", "evt_1")
                .containsEntry("method", "POST")
                .containsEntry("path", "/in/orders")
                .containsEntry("query", "a=1&b=2")
                .containsEntry("body", body)
                .containsEntry("content_type", "application/json")
                .containsEntry("verified", true);
        assertThat(text("events", "headers", id))
                .as("header order, case and repeats are kept")
                .isEqualTo(headers);
        assertThat(timestamp(row, "received_at")).isCloseTo(Instant.now(), within(1, MINUTES));
    }

    @Test
    void roundTripsDeliveries() {
        Fixture f = fixture();
        Instant due = Instant.now().plusSeconds(30).truncatedTo(ChronoUnit.MICROS);
        UUID id =
                jdbc.sql(
                                """
                                INSERT INTO deliveries
                                  (event_id, connection_id, destination_id, state, next_attempt_at)
                                VALUES (?, ?, ?, ?, ?) RETURNING id
                                """)
                        .params(
                                f.event(),
                                f.connection(),
                                f.destination(),
                                "PENDING",
                                Timestamp.from(due))
                        .query(UUID.class)
                        .single();

        Map<String, Object> row = row("deliveries", id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(row)
                .containsEntry("event_id", f.event())
                .containsEntry("connection_id", f.connection())
                .containsEntry("destination_id", f.destination())
                .containsEntry("state", "PENDING")
                .containsEntry("origin", "ingest")
                .containsEntry("replay_of", null)
                .containsEntry("attempt_count", 0)
                .containsEntry("locked_until", null)
                .containsEntry("last_status", null)
                .containsEntry("last_error", null);
        assertThat(timestamp(row, "next_attempt_at")).isEqualTo(due);
        assertThat(timestamp(row, "created_at")).isCloseTo(Instant.now(), within(1, MINUTES));
        assertThat(timestamp(row, "updated_at")).isCloseTo(Instant.now(), within(1, MINUTES));
    }

    /**
     * The dashboard counts the attempts of a period by their status. The index has the status, so
     * that the count does not read the rows, which have the headers and the start of the body.
     */
    @Test
    void attemptsAreIndexedByTheirTimeWithTheirStatus() {
        List<String> indexes =
                jdbc.sql(
                                """
                                SELECT indexdef FROM pg_indexes
                                WHERE schemaname = 'public' AND tablename = 'delivery_attempts'
                                """)
                        .query(String.class)
                        .list();

        assertThat(indexes)
                .anyMatch(index -> index.endsWith("(attempted_at) INCLUDE (status_code)"));
    }

    @Test
    void roundTripsDeliveryAttempts() {
        UUID delivery = insertDelivery(fixture(), null);
        UUID id =
                jdbc.sql(
                                """
                                INSERT INTO delivery_attempts
                                  (delivery_id, attempt_number, status_code, duration_ms,
                                   response_headers, response_snippet, error)
                                VALUES (?, ?, ?, ?, ?::jsonb, ?, ?) RETURNING id
                                """)
                        .params(
                                delivery,
                                1,
                                503,
                                120,
                                "[[\"Retry-After\", \"30\"]]",
                                "try later",
                                "HTTP 503")
                        .query(UUID.class)
                        .single();

        Map<String, Object> row = row("delivery_attempts", id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(row)
                .containsEntry("delivery_id", delivery)
                .containsEntry("attempt_number", 1)
                .containsEntry("status_code", 503)
                .containsEntry("duration_ms", 120)
                .containsEntry("response_snippet", "try later")
                .containsEntry("error", "HTTP 503");
        assertThat(text("delivery_attempts", "response_headers", id))
                .isEqualTo("[[\"Retry-After\", \"30\"]]");
        assertThat(timestamp(row, "attempted_at")).isCloseTo(Instant.now(), within(1, MINUTES));
    }

    @Test
    void idsSortByCreationTime() {
        UUID first = insertSource("first");
        UUID second = insertSource("second");

        List<UUID> ordered =
                jdbc.sql("SELECT id FROM sources WHERE id IN (?, ?) ORDER BY id")
                        .params(second, first)
                        .query(UUID.class)
                        .list();
        assertThat(ordered).containsExactly(first, second);
    }

    @Test
    void dedupeKeyIsUniquePerSource() {
        UUID source = insertSource("orders");
        UUID otherSource = insertSource("invoices");
        insertEvent(source, "evt_1");

        insertEvent(otherSource, "evt_1");
        insertEvent(source, "evt_2");
        insertEvent(source, null);
        insertEvent(source, null);

        assertThatThrownBy(() -> insertEvent(source, "evt_1"))
                .isInstanceOf(DuplicateKeyException.class);
    }

    /** The ingest path relies on this statement to detect duplicates without an error. */
    @Test
    void duplicateEventCanBeSkippedWithOnConflict() {
        UUID source = insertSource("orders");
        String insert =
                """
                INSERT INTO events (source_id, dedupe_key, method, path, headers, body, verified)
                VALUES (?, ?, 'POST', '/in/orders', '[]'::jsonb, ''::bytea, true)
                ON CONFLICT (source_id, dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING
                RETURNING id
                """;

        Optional<UUID> first =
                jdbc.sql(insert).params(source, "evt_1").query(UUID.class).optional();
        Optional<UUID> second =
                jdbc.sql(insert).params(source, "evt_1").query(UUID.class).optional();

        assertThat(first).isPresent();
        assertThat(second).isEmpty();
    }

    @Test
    void deletingAnEventDeletesItsDeliveriesAndAttempts() {
        Fixture f = fixture();
        UUID delivery = insertDelivery(f, null);
        UUID attempt = insertAttempt(delivery);

        jdbc.sql("DELETE FROM events WHERE id = ?").param(f.event()).update();

        assertThat(exists("deliveries", delivery)).isFalse();
        assertThat(exists("delivery_attempts", attempt)).isFalse();
        assertThat(exists("connections", f.connection())).isTrue();
    }

    @Test
    void deletingADeliveryKeepsItsReplaysAndClearsTheirLink() {
        Fixture f = fixture();
        UUID original = insertDelivery(f, null);
        UUID replay = insertDelivery(f, original);

        jdbc.sql("DELETE FROM deliveries WHERE id = ?").param(original).update();

        assertThat(exists("deliveries", replay)).isTrue();
        assertThat(row("deliveries", replay)).containsEntry("replay_of", null);
    }

    @Test
    void deliveryIsRetriedByHandOnce() {
        Fixture f = fixture();
        UUID failed = insertDelivery(f, null);
        UUID another = insertDelivery(f, null);
        insertRepeat(f, failed, "manual_retry");
        insertRepeat(f, another, "manual_retry");

        assertThatThrownBy(() -> insertRepeat(f, failed, "manual_retry"))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("deliveries_retry_of");
    }

    /** Only a retry is held to once. An event can be replayed as often as someone asks. */
    @Test
    void deliveryCanBeReplayedMoreThanOnceAndRetriedBesides() {
        Fixture f = fixture();
        UUID original = insertDelivery(f, null);

        insertRepeat(f, original, "replay");
        insertRepeat(f, original, "replay");
        insertRepeat(f, original, "manual_retry");
        insertRepeat(f, original, "ingest");
        insertRepeat(f, null, "manual_retry");
        insertRepeat(f, null, "manual_retry");

        assertThat(jdbc.sql("SELECT count(*) FROM deliveries").query(Long.class).single())
                .isEqualTo(7);
    }

    /** What the statement that retries goes by, to leave out what is retried already. */
    @Test
    void retryThatThereIsAlreadyCanBeSkippedWithOnConflict() {
        Fixture f = fixture();
        UUID failed = insertDelivery(f, null);
        insertRepeat(f, failed, "manual_retry");

        int stored =
                jdbc.sql(
                                """
                                INSERT INTO deliveries
                                  (event_id, connection_id, destination_id, state, origin,
                                   replay_of)
                                VALUES (?, ?, ?, 'PENDING', 'manual_retry', ?)
                                ON CONFLICT (replay_of) WHERE origin = 'manual_retry' DO NOTHING
                                """)
                        .params(f.event(), f.connection(), f.destination(), failed)
                        .update();

        assertThat(stored).isZero();
    }

    @Test
    void deletingASourceDeletesItsConnectionsEventsAndDeliveries() {
        Fixture f = fixture();
        UUID delivery = insertDelivery(f, null);

        jdbc.sql("DELETE FROM sources WHERE id = ?").param(f.source()).update();

        assertThat(exists("connections", f.connection())).isFalse();
        assertThat(exists("events", f.event())).isFalse();
        assertThat(exists("deliveries", delivery)).isFalse();
        assertThat(exists("destinations", f.destination())).isTrue();
    }

    @Test
    void deletingAConnectionDeletesItsDeliveriesButNotTheEvent() {
        Fixture f = fixture();
        UUID delivery = insertDelivery(f, null);

        jdbc.sql("DELETE FROM connections WHERE id = ?").param(f.connection()).update();

        assertThat(exists("deliveries", delivery)).isFalse();
        assertThat(exists("events", f.event())).isTrue();
    }

    @Test
    void destinationWithConnectionsCannotBeDeleted() {
        Fixture f = fixture();

        assertThatThrownBy(() ->
                        jdbc.sql("DELETE FROM destinations WHERE id = ?")
                                .param(f.destination())
                                .update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void slugIsUnique() {
        insertSource("orders");

        assertThatThrownBy(() -> insertSource("orders")).isInstanceOf(DuplicateKeyException.class);
    }

    private static final ChronoUnit MINUTES = ChronoUnit.MINUTES;

    private record Fixture(UUID source, UUID destination, UUID connection, UUID event) {}

    /** One source connected to one destination, with one event received. */
    private Fixture fixture() {
        UUID source = insertSource("orders");
        UUID destination = insertDestination();
        UUID connection =
                jdbc.sql(
                                """
                                INSERT INTO connections (source_id, destination_id, retry_policy)
                                VALUES (?, ?, '{}'::jsonb) RETURNING id
                                """)
                        .params(source, destination)
                        .query(UUID.class)
                        .single();
        return new Fixture(source, destination, connection, insertEvent(source, null));
    }

    private UUID insertSource(String slug) {
        return jdbc.sql("INSERT INTO sources (slug, name, verifier) VALUES (?, ?, ?) RETURNING id")
                .params(slug, slug, "none")
                .query(UUID.class)
                .single();
    }

    private UUID insertDestination() {
        return jdbc.sql("INSERT INTO destinations (name, url) VALUES (?, ?) RETURNING id")
                .params("Billing", "https://billing.test/hooks")
                .query(UUID.class)
                .single();
    }

    private UUID insertEvent(UUID source, String dedupeKey) {
        return jdbc.sql(
                        """
                        INSERT INTO events
                          (source_id, dedupe_key, method, path, headers, body, verified)
                        VALUES (?, ?, 'POST', '/in/orders', '[]'::jsonb, ''::bytea, true)
                        RETURNING id
                        """)
                .params(source, dedupeKey)
                .query(UUID.class)
                .single();
    }

    private UUID insertDelivery(Fixture f, UUID replayOf) {
        return jdbc.sql(
                        """
                        INSERT INTO deliveries
                          (event_id, connection_id, destination_id, state, replay_of)
                        VALUES (?, ?, ?, 'PENDING', ?) RETURNING id
                        """)
                .params(f.event(), f.connection(), f.destination(), replayOf)
                .query(UUID.class)
                .single();
    }

    private UUID insertRepeat(Fixture f, UUID replayOf, String origin) {
        return jdbc.sql(
                        """
                        INSERT INTO deliveries
                          (event_id, connection_id, destination_id, state, origin, replay_of)
                        VALUES (?, ?, ?, 'PENDING', ?, ?) RETURNING id
                        """)
                .params(f.event(), f.connection(), f.destination(), origin, replayOf)
                .query(UUID.class)
                .single();
    }

    private UUID insertAttempt(UUID delivery) {
        return jdbc.sql(
                        """
                        INSERT INTO delivery_attempts (delivery_id, attempt_number)
                        VALUES (?, 1) RETURNING id
                        """)
                .param(delivery)
                .query(UUID.class)
                .single();
    }

    private Map<String, Object> row(String table, UUID id) {
        return jdbc.sql("SELECT * FROM " + table + " WHERE id = ?").param(id).query().singleRow();
    }

    /** A jsonb column as PostgreSQL prints it. */
    private String text(String table, String column, UUID id) {
        return jdbc.sql("SELECT " + column + "::text FROM " + table + " WHERE id = ?")
                .param(id)
                .query(String.class)
                .single();
    }

    private boolean exists(String table, UUID id) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE id = ?")
                        .param(id)
                        .query(Long.class)
                        .single()
                > 0;
    }

    private static Instant timestamp(Map<String, Object> row, String column) {
        return ((Timestamp) row.get(column)).toInstant();
    }
}
