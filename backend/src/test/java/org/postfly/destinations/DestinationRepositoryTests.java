package org.postfly.destinations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.crypto.EncryptedValue;
import org.postfly.crypto.SecretCipher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class DestinationRepositoryTests {

    private static final String HEADERS = "{\"Authorization\": \"Bearer tok_s3cret\"}";
    private static final String SIGNING_SECRET = "sign_correct-horse-battery-staple";

    @Autowired private DestinationRepository destinations;

    @Autowired private SecretCipher cipher;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Test
    void insertReturnsTheStoredDestination() {
        EncryptedValue headers = cipher.encrypt(HEADERS);
        EncryptedValue signingSecret = cipher.encrypt(SIGNING_SECRET);

        Destination destination =
                destinations.insert(
                        new NewDestination(
                                "Billing",
                                "https://billing.example.com/hooks?team=a",
                                headers,
                                signingSecret,
                                2_500,
                                3,
                                true));

        assertThat(destination.id().version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(destination.name()).isEqualTo("Billing");
        assertThat(destination.url()).isEqualTo("https://billing.example.com/hooks?team=a");
        assertThat(destination.headers()).isEqualTo(headers);
        assertThat(destination.signingSecret()).isEqualTo(signingSecret);
        assertThat(destination.timeoutMs()).isEqualTo(2_500);
        assertThat(destination.maxConcurrency()).isEqualTo(3);
        assertThat(destination.paused()).isTrue();
        assertThat(destination.createdAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(destination.updatedAt()).isEqualTo(destination.createdAt());
    }

    @Test
    void findsADestinationById() {
        Destination destination = data.destination();

        assertThat(destinations.findById(destination.id())).contains(destination);
        assertThat(destinations.findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void headersAndSigningSecretAreStoredEncryptedAndCanBeDecrypted() {
        Destination destination =
                destinations.insert(
                        new NewDestination(
                                "Billing",
                                "https://example.com/hooks",
                                cipher.encrypt(HEADERS),
                                cipher.encrypt(SIGNING_SECRET),
                                10_000,
                                5,
                                false));

        Map<String, Object> stored =
                jdbc.sql("SELECT headers_enc, signing_secret_enc FROM destinations WHERE id = ?")
                        .param(destination.id())
                        .query()
                        .singleRow();
        assertThat(latin1(stored.get("headers_enc"))).doesNotContain("tok_s3cret");
        assertThat(latin1(stored.get("signing_secret_enc"))).doesNotContain(SIGNING_SECRET);
        Destination found = destinations.findById(destination.id()).orElseThrow();
        assertThat(cipher.decryptToString(found.headers())).isEqualTo(HEADERS);
        assertThat(cipher.decryptToString(found.signingSecret())).isEqualTo(SIGNING_SECRET);
    }

    @Test
    void destinationWithoutHeadersOrSigningSecretHasNone() {
        Destination destination = data.destination();

        Destination found = destinations.findById(destination.id()).orElseThrow();
        assertThat(found.headers()).isNull();
        assertThat(found.signingSecret()).isNull();
    }

    @Test
    void findAllReturnsDestinationsOldestFirst() {
        Destination first = data.destination();
        Destination second = data.destination();

        assertThat(destinations.findAll()).containsSubsequence(first, second);
    }

    @Test
    void updateSavesEveryChangeableField() {
        Destination destination = data.destination();
        backdate(destination.id());
        Destination before = destinations.findById(destination.id()).orElseThrow();
        EncryptedValue headers = cipher.encrypt(HEADERS);
        EncryptedValue signingSecret = cipher.encrypt(SIGNING_SECRET);

        Destination updated =
                destinations
                        .update(
                                new Destination(
                                        destination.id(),
                                        "Billing v2",
                                        "https://example.com/v2",
                                        headers,
                                        signingSecret,
                                        30_000,
                                        1,
                                        true,
                                        Instant.EPOCH,
                                        Instant.EPOCH))
                        .orElseThrow();

        assertThat(updated).isEqualTo(destinations.findById(destination.id()).orElseThrow());
        assertThat(updated.name()).isEqualTo("Billing v2");
        assertThat(updated.url()).isEqualTo("https://example.com/v2");
        assertThat(updated.headers()).isEqualTo(headers);
        assertThat(updated.signingSecret()).isEqualTo(signingSecret);
        assertThat(updated.timeoutMs()).isEqualTo(30_000);
        assertThat(updated.maxConcurrency()).isEqualTo(1);
        assertThat(updated.paused()).isTrue();
        assertThat(updated.createdAt())
                .as("created_at never changes")
                .isEqualTo(before.createdAt());
        assertThat(updated.updatedAt())
                .isAfter(before.updatedAt())
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void updateOfAMissingDestinationReturnsEmpty() {
        Destination destination = data.destination();
        destinations.delete(destination.id());

        assertThat(destinations.update(destination)).isEmpty();
    }

    @Test
    void deleteRemovesTheDestination() {
        Destination destination = data.destination();

        assertThat(destinations.delete(destination.id())).isTrue();
        assertThat(destinations.findById(destination.id())).isEmpty();
        assertThat(destinations.delete(destination.id())).as("already gone").isFalse();
    }

    @Test
    void destinationUsedByAConnectionCannotBeDeleted() {
        Destination destination = data.destination();
        data.connection(data.source("orders"), destination);

        assertThatThrownBy(() -> destinations.delete(destination.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private static String latin1(Object bytes) {
        return new String((byte[]) bytes, StandardCharsets.ISO_8859_1);
    }

    /** Moves the row's timestamps into the past, so a later change of updated_at shows. */
    private void backdate(UUID id) {
        jdbc.sql(
                        """
                        UPDATE destinations
                        SET created_at = now() - interval '1 hour',
                            updated_at = now() - interval '1 hour'
                        WHERE id = ?
                        """)
                .param(id)
                .update();
    }
}
