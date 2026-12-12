package org.postfly.destinations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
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

    @Autowired private EntityManager entityManager;

    @Test
    void savedDestinationIsReadBackWithEveryField() {
        EncryptedValue headers = cipher.encrypt(HEADERS);
        EncryptedValue signingSecret = cipher.encrypt(SIGNING_SECRET);
        Destination destination =
                new Destination("Billing", "https://billing.example.com/hooks?team=a");
        destination.setHeaders(headers);
        destination.setSigningSecret(signingSecret);
        destination.setTimeoutMs(2_500);
        destination.setMaxConcurrency(3);
        destination.setPaused(true);

        UUID id = destinations.saveAndFlush(destination).getId();

        Destination found = reload(id);
        assertThat(found).as("read from the database, not from memory").isNotSameAs(destination);
        assertThat(found.getId().version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(found.getName()).isEqualTo("Billing");
        assertThat(found.getUrl()).isEqualTo("https://billing.example.com/hooks?team=a");
        assertThat(found.getHeaders()).isEqualTo(headers);
        assertThat(found.getSigningSecret()).isEqualTo(signingSecret);
        assertThat(found.getTimeoutMs()).isEqualTo(2_500);
        assertThat(found.getMaxConcurrency()).isEqualTo(3);
        assertThat(found.isPaused()).isTrue();
        assertThat(found.getCreatedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(found.getUpdatedAt())
                .as("a new destination was last changed when it was created")
                .isCloseTo(found.getCreatedAt(), within(1, ChronoUnit.SECONDS));
    }

    @Test
    void savedDestinationCarriesTheTimesThatWereStored() {
        Destination destination = data.destination();

        Destination found = reload(destination.getId());
        assertThat(destination.getCreatedAt()).isEqualTo(found.getCreatedAt());
        assertThat(destination.getUpdatedAt()).isEqualTo(found.getUpdatedAt());
    }

    @Test
    void newDestinationStartsWithTheValuesThatTheTableGivesByDefault() {
        UUID byTable =
                jdbc.sql(
                                """
                                INSERT INTO destinations (name, url)
                                VALUES ('Billing', 'https://example.com/hooks')
                                RETURNING id
                                """)
                        .query(UUID.class)
                        .single();
        UUID byClass =
                destinations
                        .saveAndFlush(new Destination("Billing", "https://example.com/hooks"))
                        .getId();

        Destination expected = reload(byTable);
        Destination found = reload(byClass);
        assertThat(found.getTimeoutMs()).isEqualTo(expected.getTimeoutMs()).isEqualTo(10_000);
        assertThat(found.getMaxConcurrency()).isEqualTo(expected.getMaxConcurrency()).isEqualTo(5);
        assertThat(found.isPaused()).isEqualTo(expected.isPaused()).isFalse();
        assertThat(found.getHeaders()).isEqualTo(expected.getHeaders()).isNull();
        assertThat(found.getSigningSecret()).isEqualTo(expected.getSigningSecret()).isNull();
        assertThat(expected.getId().version()).isEqualTo(7);
        assertThat(expected.getCreatedAt()).isNotNull();
        assertThat(expected.getUpdatedAt()).isNotNull();
    }

    @Test
    void findsADestinationById() {
        UUID id = data.destination().getId();
        entityManager.clear();

        assertThat(destinations.findById(id)).get().extracting(Destination::getId).isEqualTo(id);
        assertThat(destinations.findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void headersAndSigningSecretAreStoredEncryptedAndCanBeDecrypted() {
        Destination destination = new Destination("Billing", "https://example.com/hooks");
        destination.setHeaders(cipher.encrypt(HEADERS));
        destination.setSigningSecret(cipher.encrypt(SIGNING_SECRET));
        UUID id = destinations.saveAndFlush(destination).getId();

        Map<String, Object> stored =
                jdbc.sql("SELECT headers_enc, signing_secret_enc FROM destinations WHERE id = ?")
                        .param(id)
                        .query()
                        .singleRow();
        assertThat(latin1(stored.get("headers_enc"))).doesNotContain("tok_s3cret");
        assertThat(latin1(stored.get("signing_secret_enc"))).doesNotContain(SIGNING_SECRET);
        assertThat(decrypted(stored.get("headers_enc")))
                .as("each value is in its own column")
                .isEqualTo(HEADERS);
        assertThat(decrypted(stored.get("signing_secret_enc"))).isEqualTo(SIGNING_SECRET);
        Destination found = reload(id);
        assertThat(cipher.decryptToString(found.getHeaders())).isEqualTo(HEADERS);
        assertThat(cipher.decryptToString(found.getSigningSecret())).isEqualTo(SIGNING_SECRET);
    }

    @Test
    void destinationWithoutHeadersOrSigningSecretHasNone() {
        UUID id = data.destination().getId();

        Destination found = reload(id);
        assertThat(found.getHeaders()).isNull();
        assertThat(found.getSigningSecret()).isNull();
        assertThat(
                        jdbc.sql(
                                        """
                                        SELECT headers_enc IS NULL AND signing_secret_enc IS NULL
                                        FROM destinations WHERE id = ?
                                        """)
                                .param(id)
                                .query(Boolean.class)
                                .single())
                .isTrue();
    }

    @Test
    void listsDestinationsOldestFirst() {
        List<UUID> created = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            created.add(data.destination().getId());
        }
        entityManager.clear();

        assertThat(destinations.findAllByOrderById())
                .extracting(Destination::getId)
                .containsSubsequence(created);
    }

    @Test
    void changesAreSavedWithANewUpdateTime() {
        UUID id = data.destination().getId();
        backdate(id);
        Destination destination = reload(id);
        Instant createdAt = destination.getCreatedAt();
        Instant updatedAt = destination.getUpdatedAt();
        EncryptedValue headers = cipher.encrypt(HEADERS);
        EncryptedValue signingSecret = cipher.encrypt(SIGNING_SECRET);

        destination.rename("Billing v2");
        destination.setUrl("https://example.com/v2");
        destination.setHeaders(headers);
        destination.setSigningSecret(signingSecret);
        destination.setTimeoutMs(30_000);
        destination.setMaxConcurrency(1);
        destination.setPaused(true);
        destinations.saveAndFlush(destination);

        Destination found = reload(id);
        assertThat(found.getName()).isEqualTo("Billing v2");
        assertThat(found.getUrl()).isEqualTo("https://example.com/v2");
        assertThat(found.getHeaders()).isEqualTo(headers);
        assertThat(found.getSigningSecret()).isEqualTo(signingSecret);
        assertThat(found.getTimeoutMs()).isEqualTo(30_000);
        assertThat(found.getMaxConcurrency()).isEqualTo(1);
        assertThat(found.isPaused()).isTrue();
        assertThat(found.getCreatedAt()).as("created_at never changes").isEqualTo(createdAt);
        assertThat(createdAt).isBefore(Instant.now().minus(50, ChronoUnit.MINUTES));
        assertThat(found.getUpdatedAt())
                .isAfter(updatedAt)
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void creationTimeIsNeverWrittenAgain() {
        Destination destination = data.destination();
        Instant inMemory = destination.getCreatedAt();
        backdate(destination.getId());

        destination.rename("Billing v2");
        destinations.saveAndFlush(destination);

        Destination found = reload(destination.getId());
        assertThat(found.getName()).isEqualTo("Billing v2");
        assertThat(found.getCreatedAt())
                .as("the time in the table, not the one the changed object carried")
                .isBefore(inMemory.minus(50, ChronoUnit.MINUTES));
    }

    @Test
    void destinationThatWasNotChangedKeepsItsUpdateTime() {
        UUID id = data.destination().getId();
        backdate(id);
        Destination destination = reload(id);
        Instant updatedAt = destination.getUpdatedAt();

        destination.rename(destination.getName());
        destination.setPaused(false);
        destinations.saveAndFlush(destination);

        assertThat(reload(id).getUpdatedAt()).isEqualTo(updatedAt);
    }

    @Test
    void headersAndSigningSecretCanBeRemoved() {
        Destination destination = new Destination("Billing", "https://example.com/hooks");
        destination.setHeaders(cipher.encrypt(HEADERS));
        destination.setSigningSecret(cipher.encrypt(SIGNING_SECRET));
        UUID id = destinations.saveAndFlush(destination).getId();

        Destination loaded = reload(id);
        loaded.setHeaders(null);
        loaded.setSigningSecret(null);
        destinations.saveAndFlush(loaded);

        Destination found = reload(id);
        assertThat(found.getHeaders()).isNull();
        assertThat(found.getSigningSecret()).isNull();
    }

    @Test
    void deleteRemovesTheDestination() {
        UUID id = data.destination().getId();

        destinations.deleteById(id);
        destinations.flush();

        entityManager.clear();
        assertThat(destinations.findById(id)).isEmpty();
        assertThat(
                        jdbc.sql("SELECT count(*) FROM destinations WHERE id = ?")
                                .param(id)
                                .query(Long.class)
                                .single())
                .isZero();
        assertThatCode(() -> destinations.deleteById(id))
                .as("already gone")
                .doesNotThrowAnyException();
    }

    @Test
    void destinationUsedByAConnectionCannotBeDeleted() {
        Destination destination = data.destination();
        data.connection(data.source("orders"), destination);
        // A deletion does not have the connection in memory. Only the database knows about it.
        entityManager.clear();

        destinations.deleteById(destination.getId());

        assertThatThrownBy(() -> destinations.flush())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private static String latin1(Object bytes) {
        return new String((byte[]) bytes, StandardCharsets.ISO_8859_1);
    }

    private String decrypted(Object bytes) {
        return cipher.decryptToString(new EncryptedValue((byte[]) bytes));
    }

    /** Reads the destination from the database again, and not from what the test already holds. */
    private Destination reload(UUID id) {
        entityManager.flush();
        entityManager.clear();
        return destinations.findById(id).orElseThrow();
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
