package org.postfly.sources;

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
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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
class SourceRepositoryTests {

    private static final String SECRET = "whsec_correct-horse-battery-staple";

    @Autowired private SourceRepository sources;

    @Autowired private SecretCipher cipher;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private EntityManager entityManager;

    @Test
    void savedSourceIsReadBackWithEveryField() {
        EncryptedValue secret = cipher.encrypt(SECRET);
        Source source = new Source("stripe-live", "Stripe (live)", "stripe");
        source.setVerifierConfig(
                data.json("{\"toleranceSeconds\": 300, \"nested\": {\"a\": [1]}}"));
        source.setSecret(secret);
        source.setDedupeMode(DedupeMode.HEADER);
        source.setDedupeHeader("X-Request-Id");
        source.setEnabled(false);

        UUID id = sources.saveAndFlush(source).getId();

        Source found = reload(id);
        assertThat(found).as("read from the database, not from memory").isNotSameAs(source);
        assertThat(found.getId().version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(found.getSlug()).isEqualTo("stripe-live");
        assertThat(found.getName()).isEqualTo("Stripe (live)");
        assertThat(found.getVerifier()).isEqualTo("stripe");
        assertThat(found.getVerifierConfig())
                .isEqualTo(data.json("{\"toleranceSeconds\": 300, \"nested\": {\"a\": [1]}}"));
        assertThat(found.getSecret()).isEqualTo(secret);
        assertThat(found.getDedupeMode()).isEqualTo(DedupeMode.HEADER);
        assertThat(found.getDedupeHeader()).isEqualTo("X-Request-Id");
        assertThat(found.isEnabled()).isFalse();
        assertThat(found.getCreatedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(found.getUpdatedAt())
                .as("a new source was last changed when it was created")
                .isCloseTo(found.getCreatedAt(), within(1, ChronoUnit.SECONDS));
    }

    @Test
    void savedSourceCarriesTheTimesThatWereStored() {
        Source source = sources.saveAndFlush(new Source("orders", "Orders", "none"));

        Source found = reload(source.getId());
        assertThat(source.getCreatedAt()).isEqualTo(found.getCreatedAt());
        assertThat(source.getUpdatedAt()).isEqualTo(found.getUpdatedAt());
    }

    @Test
    void newSourceStartsWithTheValuesThatTheTableGivesByDefault() {
        UUID byTable =
                jdbc.sql(
                                """
                                INSERT INTO sources (slug, name, verifier)
                                VALUES ('by-table', 'Orders', 'none')
                                RETURNING id
                                """)
                        .query(UUID.class)
                        .single();
        UUID byClass = sources.saveAndFlush(new Source("by-class", "Orders", "none")).getId();

        Source expected = reload(byTable);
        Source found = reload(byClass);
        assertThat(found.getVerifierConfig())
                .isEqualTo(expected.getVerifierConfig())
                .isEqualTo(data.json("{}"));
        assertThat(found.getSecret()).isEqualTo(expected.getSecret()).isNull();
        assertThat(found.getDedupeMode())
                .isEqualTo(expected.getDedupeMode())
                .isEqualTo(DedupeMode.PROVIDER_ID);
        assertThat(found.getDedupeHeader()).isEqualTo(expected.getDedupeHeader()).isNull();
        assertThat(found.isEnabled()).isEqualTo(expected.isEnabled()).isTrue();
        assertThat(expected.getId().version()).isEqualTo(7);
        assertThat(expected.getCreatedAt()).isNotNull();
        assertThat(expected.getUpdatedAt()).isNotNull();
    }

    @Test
    void findsASourceByIdAndBySlug() {
        UUID id = data.source("orders").getId();
        entityManager.clear();

        assertThat(sources.findById(id)).get().extracting(Source::getSlug).isEqualTo("orders");
        assertThat(sources.findBySlug("orders")).get().extracting(Source::getId).isEqualTo(id);
    }

    @Test
    void findsNothingForAnUnknownIdOrSlug() {
        data.source("orders");

        assertThat(sources.findById(UUID.randomUUID())).isEmpty();
        assertThat(sources.findBySlug("invoices")).isEmpty();
        assertThat(sources.findBySlug("ORDERS")).as("slugs are compared as they are").isEmpty();
    }

    @Test
    void secretIsStoredEncryptedAndCanBeDecrypted() {
        Source source = new Source("orders", "Orders", "hmac");
        source.setSecret(cipher.encrypt(SECRET));
        UUID id = sources.saveAndFlush(source).getId();

        byte[] stored =
                jdbc.sql("SELECT secret_enc FROM sources WHERE id = ?")
                        .param(id)
                        .query(byte[].class)
                        .single();
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain(SECRET);
        assertThat(cipher.decryptToString(reload(id).getSecret())).isEqualTo(SECRET);
    }

    @Test
    void sourceWithoutASecretHasNone() {
        Source source = data.source("orders");

        assertThat(source.getSecret()).isNull();
        assertThat(reload(source.getId()).getSecret()).isNull();
        assertThat(
                        jdbc.sql("SELECT secret_enc IS NULL FROM sources WHERE id = ?")
                                .param(source.getId())
                                .query(Boolean.class)
                                .single())
                .isTrue();
    }

    @ParameterizedTest
    @EnumSource(DedupeMode.class)
    void everyDedupeModeIsStoredAsItsValueAndReadBack(DedupeMode mode) {
        Source source = new Source("orders", "Orders", "none");
        source.setDedupeMode(mode);
        UUID id = sources.saveAndFlush(source).getId();

        assertThat(
                        jdbc.sql("SELECT dedupe_mode FROM sources WHERE id = ?")
                                .param(id)
                                .query(String.class)
                                .single())
                .isEqualTo(mode.dbValue());
        assertThat(reload(id).getDedupeMode()).isEqualTo(mode);
    }

    @Test
    void verifierConfigIsStoredAsJson() {
        Source source = new Source("orders", "Orders", "hmac");
        source.setVerifierConfig(data.json("{\"header\": \"X-Signature\"}"));
        UUID id = sources.saveAndFlush(source).getId();

        assertThat(
                        jdbc.sql("SELECT verifier_config ->> 'header' FROM sources WHERE id = ?")
                                .param(id)
                                .query(String.class)
                                .single())
                .isEqualTo("X-Signature");
    }

    @Test
    void listsSourcesOldestFirst() {
        List<UUID> created = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            created.add(data.source("source-" + i).getId());
        }
        entityManager.clear();

        assertThat(sources.findAllByOrderById())
                .extracting(Source::getId)
                .containsSubsequence(created);
    }

    @Test
    void changesAreSavedWithANewUpdateTime() {
        UUID id = data.source("orders").getId();
        backdate(id);
        Source source = reload(id);
        Instant createdAt = source.getCreatedAt();
        Instant updatedAt = source.getUpdatedAt();
        EncryptedValue secret = cipher.encrypt(SECRET);

        source.setSlug("orders-v2");
        source.rename("Orders v2");
        source.setVerifier("hmac");
        source.setVerifierConfig(data.json("{\"header\": \"X-Signature\"}"));
        source.setSecret(secret);
        source.setDedupeMode(DedupeMode.BODY_HASH);
        source.setDedupeHeader("X-Ignored");
        source.setEnabled(false);
        sources.saveAndFlush(source);

        Source found = reload(id);
        assertThat(found.getSlug()).isEqualTo("orders-v2");
        assertThat(found.getName()).isEqualTo("Orders v2");
        assertThat(found.getVerifier()).isEqualTo("hmac");
        assertThat(found.getVerifierConfig()).isEqualTo(data.json("{\"header\": \"X-Signature\"}"));
        assertThat(found.getSecret()).isEqualTo(secret);
        assertThat(found.getDedupeMode()).isEqualTo(DedupeMode.BODY_HASH);
        assertThat(found.getDedupeHeader()).isEqualTo("X-Ignored");
        assertThat(found.isEnabled()).isFalse();
        assertThat(found.getCreatedAt()).as("created_at never changes").isEqualTo(createdAt);
        assertThat(createdAt).isBefore(Instant.now().minus(50, ChronoUnit.MINUTES));
        assertThat(found.getUpdatedAt())
                .isAfter(updatedAt)
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void creationTimeIsNeverWrittenAgain() {
        Source source = data.source("orders");
        Instant inMemory = source.getCreatedAt();
        backdate(source.getId());

        source.rename("Orders v2");
        sources.saveAndFlush(source);

        Source found = reload(source.getId());
        assertThat(found.getName()).isEqualTo("Orders v2");
        assertThat(found.getCreatedAt())
                .as("the time in the table, not the one the changed object carried")
                .isBefore(inMemory.minus(50, ChronoUnit.MINUTES));
    }

    @Test
    void sourceThatWasNotChangedKeepsItsUpdateTime() {
        UUID id = data.source("orders").getId();
        backdate(id);
        Source source = reload(id);
        Instant updatedAt = source.getUpdatedAt();

        source.rename(source.getName());
        source.setVerifierConfig(data.json("{}"));
        sources.saveAndFlush(source);

        assertThat(reload(id).getUpdatedAt()).isEqualTo(updatedAt);
    }

    @Test
    void secretCanBeRemoved() {
        Source source = new Source("orders", "Orders", "hmac");
        source.setSecret(cipher.encrypt(SECRET));
        UUID id = sources.saveAndFlush(source).getId();

        Source loaded = reload(id);
        loaded.setSecret(null);
        sources.saveAndFlush(loaded);

        assertThat(reload(id).getSecret()).isNull();
    }

    @Test
    void takenSlugIsRefusedForANewSource() {
        data.source("orders");

        assertThatThrownBy(() -> data.source("orders"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void takenSlugIsRefusedForAChangedSource() {
        data.source("orders");
        Source other = data.source("invoices");

        other.setSlug("orders");

        assertThatThrownBy(() -> sources.saveAndFlush(other))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deleteRemovesTheSource() {
        UUID id = data.source("orders").getId();

        sources.deleteById(id);
        sources.flush();

        entityManager.clear();
        assertThat(sources.findById(id)).isEmpty();
        assertThat(
                        jdbc.sql("SELECT count(*) FROM sources WHERE id = ?")
                                .param(id)
                                .query(Long.class)
                                .single())
                .isZero();
        assertThatCode(() -> sources.deleteById(id)).as("already gone").doesNotThrowAnyException();
    }

    @Test
    void deleteWithIdSaysWhetherThereWasASource() {
        UUID id = data.source("orders").getId();
        UUID other = data.source("refunds").getId();

        assertThat(sources.deleteWithId(UUID.randomUUID())).isZero();
        assertThat(sources.deleteWithId(id)).isEqualTo(1);
        assertThat(sources.deleteWithId(id)).as("already gone").isZero();

        assertThat(jdbc.sql("SELECT id FROM sources").query(UUID.class).list())
                .containsExactly(other);
        assertThat(sources.findById(id)).as("also for what the test has read").isEmpty();
    }

    @Test
    void lockByIdReadsTheSourceAsItIsStored() {
        Source saved =
                data.source(
                        "orders",
                        "Orders",
                        "hmac",
                        data.json("{\"header\": \"X-Signature\"}"),
                        cipher.encrypt("s3cret"),
                        DedupeMode.HEADER,
                        "X-Request-Id",
                        false);
        entityManager.clear();

        Source locked = sources.lockById(saved.getId()).orElseThrow();

        assertThat(locked.getId()).isEqualTo(saved.getId());
        assertThat(locked.getSlug()).isEqualTo("orders");
        assertThat(locked.getName()).isEqualTo("Orders");
        assertThat(locked.getVerifier()).isEqualTo("hmac");
        assertThat(locked.getVerifierConfig())
                .isEqualTo(data.json("{\"header\": \"X-Signature\"}"));
        assertThat(cipher.decryptToString(locked.getSecret())).isEqualTo("s3cret");
        assertThat(locked.getDedupeMode()).isEqualTo(DedupeMode.HEADER);
        assertThat(locked.getDedupeHeader()).isEqualTo("X-Request-Id");
        assertThat(locked.isEnabled()).isFalse();
        assertThat(sources.lockById(UUID.randomUUID())).isEmpty();
    }

    /** What is read under the lock is the source that Hibernate saves changes of. */
    @Test
    void changeOfALockedSourceIsSaved() {
        UUID id = data.source("orders").getId();
        entityManager.clear();

        Source locked = sources.lockById(id).orElseThrow();
        locked.rename("Renamed");

        assertThat(reload(id).getName()).isEqualTo("Renamed");
    }

    /** Reads the source from the database again, and not from what the test already holds. */
    private Source reload(UUID id) {
        entityManager.flush();
        entityManager.clear();
        return sources.findById(id).orElseThrow();
    }

    /** Moves the row's timestamps into the past, so a later change of updated_at shows. */
    private void backdate(UUID id) {
        jdbc.sql(
                        """
                        UPDATE sources
                        SET created_at = now() - interval '1 hour',
                            updated_at = now() - interval '1 hour'
                        WHERE id = ?
                        """)
                .param(id)
                .update();
    }
}
