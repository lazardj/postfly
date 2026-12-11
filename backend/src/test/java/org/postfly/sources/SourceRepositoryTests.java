package org.postfly.sources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.crypto.EncryptedValue;
import org.postfly.crypto.SecretCipher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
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

    @Test
    void insertReturnsTheStoredSource() {
        EncryptedValue secret = cipher.encrypt(SECRET);

        Source source =
                sources.insert(
                        new NewSource(
                                "stripe-live",
                                "Stripe (live)",
                                "stripe",
                                data.json("{\"toleranceSeconds\": 300, \"nested\": {\"a\": [1]}}"),
                                secret,
                                DedupeMode.HEADER,
                                "X-Request-Id",
                                false));

        assertThat(source.id().version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(source.slug()).isEqualTo("stripe-live");
        assertThat(source.name()).isEqualTo("Stripe (live)");
        assertThat(source.verifier()).isEqualTo("stripe");
        assertThat(source.verifierConfig())
                .isEqualTo(data.json("{\"toleranceSeconds\": 300, \"nested\": {\"a\": [1]}}"));
        assertThat(source.secret()).isEqualTo(secret);
        assertThat(source.dedupeMode()).isEqualTo(DedupeMode.HEADER);
        assertThat(source.dedupeHeader()).isEqualTo("X-Request-Id");
        assertThat(source.enabled()).isFalse();
        assertThat(source.createdAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(source.updatedAt()).isEqualTo(source.createdAt());
    }

    @Test
    void findsASourceByIdAndBySlug() {
        Source source = data.source("orders");

        assertThat(sources.findById(source.id())).contains(source);
        assertThat(sources.findBySlug("orders")).contains(source);
    }

    @Test
    void findsNothingForAnUnknownIdOrSlug() {
        data.source("orders");

        assertThat(sources.findById(UUID.randomUUID())).isEmpty();
        assertThat(sources.findBySlug("invoices")).isEmpty();
    }

    @Test
    void secretIsStoredEncryptedAndCanBeDecrypted() {
        Source source =
                sources.insert(
                        new NewSource(
                                "orders",
                                "Orders",
                                "hmac",
                                data.json("{}"),
                                cipher.encrypt(SECRET),
                                DedupeMode.NONE,
                                null,
                                true));

        byte[] stored =
                jdbc.sql("SELECT secret_enc FROM sources WHERE id = ?")
                        .param(source.id())
                        .query(byte[].class)
                        .single();
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain(SECRET);
        Source found = sources.findById(source.id()).orElseThrow();
        assertThat(cipher.decryptToString(found.secret())).isEqualTo(SECRET);
    }

    @Test
    void sourceWithoutASecretHasNone() {
        Source source = data.source("orders");

        assertThat(source.secret()).isNull();
        assertThat(sources.findById(source.id()).orElseThrow().secret()).isNull();
    }

    @ParameterizedTest
    @EnumSource(DedupeMode.class)
    void everyDedupeModeRoundTrips(DedupeMode mode) {
        Source source =
                sources.insert(
                        new NewSource(
                                "orders",
                                "Orders",
                                "none",
                                data.json("{}"),
                                null,
                                mode,
                                null,
                                true));

        assertThat(sources.findById(source.id()).orElseThrow().dedupeMode()).isEqualTo(mode);
    }

    @Test
    void findAllReturnsSourcesOldestFirst() {
        Source first = data.source("first");
        Source second = data.source("second");
        Source third = data.source("third");

        assertThat(sources.findAll()).containsSubsequence(first, second, third);
    }

    @Test
    void updateSavesEveryChangeableField() {
        Source source = data.source("orders");
        backdate(source.id());
        Source before = sources.findById(source.id()).orElseThrow();
        EncryptedValue secret = cipher.encrypt(SECRET);

        Source updated =
                sources.update(
                                new Source(
                                        source.id(),
                                        "orders-v2",
                                        "Orders v2",
                                        "hmac",
                                        data.json("{\"header\": \"X-Signature\"}"),
                                        secret,
                                        DedupeMode.BODY_HASH,
                                        "X-Ignored",
                                        false,
                                        Instant.EPOCH,
                                        Instant.EPOCH))
                        .orElseThrow();

        assertThat(updated).isEqualTo(sources.findById(source.id()).orElseThrow());
        assertThat(updated.slug()).isEqualTo("orders-v2");
        assertThat(updated.name()).isEqualTo("Orders v2");
        assertThat(updated.verifier()).isEqualTo("hmac");
        assertThat(updated.verifierConfig()).isEqualTo(data.json("{\"header\": \"X-Signature\"}"));
        assertThat(updated.secret()).isEqualTo(secret);
        assertThat(updated.dedupeMode()).isEqualTo(DedupeMode.BODY_HASH);
        assertThat(updated.dedupeHeader()).isEqualTo("X-Ignored");
        assertThat(updated.enabled()).isFalse();
        assertThat(updated.createdAt())
                .as("created_at never changes")
                .isEqualTo(before.createdAt());
        assertThat(updated.updatedAt())
                .isAfter(before.updatedAt())
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void updateCanRemoveTheSecret() {
        Source source =
                sources.insert(
                        new NewSource(
                                "orders",
                                "Orders",
                                "hmac",
                                data.json("{}"),
                                cipher.encrypt(SECRET),
                                DedupeMode.NONE,
                                null,
                                true));

        Source updated =
                sources.update(
                                new Source(
                                        source.id(),
                                        source.slug(),
                                        source.name(),
                                        "none",
                                        source.verifierConfig(),
                                        null,
                                        source.dedupeMode(),
                                        source.dedupeHeader(),
                                        source.enabled(),
                                        source.createdAt(),
                                        source.updatedAt()))
                        .orElseThrow();

        assertThat(updated.secret()).isNull();
    }

    @Test
    void updateOfAMissingSourceReturnsEmpty() {
        Source source = data.source("orders");
        sources.delete(source.id());

        assertThat(sources.update(source)).isEmpty();
    }

    @Test
    void insertRejectsATakenSlug() {
        data.source("orders");

        assertThatThrownBy(() -> data.source("orders")).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void updateRejectsATakenSlug() {
        data.source("orders");
        Source other = data.source("invoices");
        Source renamed =
                new Source(
                        other.id(),
                        "orders",
                        other.name(),
                        other.verifier(),
                        other.verifierConfig(),
                        other.secret(),
                        other.dedupeMode(),
                        other.dedupeHeader(),
                        other.enabled(),
                        other.createdAt(),
                        other.updatedAt());

        assertThatThrownBy(() -> sources.update(renamed)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void deleteRemovesTheSource() {
        Source source = data.source("orders");

        assertThat(sources.delete(source.id())).isTrue();
        assertThat(sources.findById(source.id())).isEmpty();
        assertThat(sources.delete(source.id())).as("already gone").isFalse();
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
