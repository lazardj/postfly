package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.InvalidInputException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;

/** These tests commit their rows and clean up afterwards. */
@IntegrationTest
class ApiKeysTests {

    private static final Instant START = Instant.parse("2026-03-01T10:00:00Z");
    private static final Duration MINUTE = Duration.ofMinutes(1);

    @Autowired private ApiKeyRepository repository;

    @Autowired private UserRepository users;

    @Autowired private AdminAccounts accounts;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    private UUID admin;

    @BeforeEach
    void createTheAdmin() {
        data.deleteEverything();
        admin =
                accounts.createFirst("ana@example.test", "correct horse battery staple")
                        .orElseThrow()
                        .getId();
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    // Creating a key

    @Test
    void keyIsStoredAsItsHashWithItsFirstCharacters() throws Exception {
        ApiKeys.Created created = at(START).create("ci", admin);

        String secret = created.secret();
        byte[] sha256 =
                MessageDigest.getInstance("SHA-256")
                        .digest(secret.getBytes(StandardCharsets.UTF_8));
        Map<String, Object> row = row(created.key().getId());
        assertThat(secret).matches("pf_[A-Za-z0-9]{43}");
        assertThat(row)
                .containsEntry("name", "ci")
                .containsEntry("prefix", secret.substring(0, 11))
                .containsEntry("key_hash", HexFormat.of().formatHex(sha256))
                .containsEntry("created_by", admin)
                .containsEntry("created_at", Timestamp.from(START))
                .containsEntry("last_used_at", null)
                .containsEntry("revoked_at", null);
        assertThat(row.values())
                .as("no column holds the key, or the part of it that is not shown")
                .noneMatch(value -> String.valueOf(value).contains(secret.substring(11)));
        assertThat(created.key().getId().version()).as("ids are UUIDv7").isEqualTo(7);
    }

    /** So that the answer which shows the new key names the same time as every later one. */
    @Test
    void timeOfCreationIsKeptToTheMicrosecondAsTheDatabaseKeepsIt() {
        ApiKeys.Created created = at(START.plusNanos(123_456_789)).create("ci", admin);

        assertThat(created.key().getCreatedAt()).isEqualTo(START.plusNanos(123_456_000));
        assertThat(repository.findById(created.key().getId()).orElseThrow().getCreatedAt())
                .isEqualTo(START.plusNanos(123_456_000));
    }

    @Test
    void whatCreatingAKeyReturnsAgreesWithWhatIsStored() {
        ApiKey returned = at(START).create("ci", admin).key();

        ApiKey stored = repository.findById(returned.getId()).orElseThrow();
        assertThat(returned.getName()).isEqualTo(stored.getName()).isEqualTo("ci");
        assertThat(returned.getPrefix()).isEqualTo(stored.getPrefix());
        assertThat(returned.getKeyHash()).isEqualTo(stored.getKeyHash());
        assertThat(returned.getLastUsedAt()).isNull();
        assertThat(returned.getRevokedAt()).isNull();
        assertThat(returned.isRevoked()).isFalse();
    }

    @Test
    void nameIsStoredWithoutTheSpacesAroundIt() {
        ApiKeys.Created created = at(START).create("  ci deploys \t", admin);

        assertThat(created.key().getName()).isEqualTo("ci deploys");
        assertThat(row(created.key().getId())).containsEntry("name", "ci deploys");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "\n", "\t "})
    void keyNeedsAName(String name) {
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> at(START).create(name, admin));

        assertThat(refused).hasMessage("Give the API key a name.");
        assertThat(refused.field()).isEqualTo("name");
        assertThat(rows()).isZero();
    }

    /** A name is shown in a list and written to no log, but it must stay one line. */
    @ParameterizedTest
    @ValueSource(strings = {"a\nb", "a\rb", "a\tb", "a\u0000b", "a\u007fb", "a\u0085b"})
    void nameCannotHaveControlCharacters(String name) {
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> at(START).create(name, admin));

        assertThat(refused)
                .hasMessage("The name cannot have line breaks or other control characters.");
        assertThat(refused.field()).isEqualTo("name");
        assertThat(rows()).isZero();
    }

    @Test
    void nameCanHaveAHundredCharacters() {
        String longest = "x".repeat(ApiKeys.NAME_MAX);

        ApiKeys.Created created = at(START).create(longest, admin);
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> at(START).create(longest + "x", admin));

        assertThat(ApiKeys.NAME_MAX).isEqualTo(100);
        assertThat(created.key().getName()).isEqualTo(longest);
        assertThat(refused).hasMessage("The name can have up to 100 characters.");
        assertThat(refused.field()).isEqualTo("name");
        assertThat(rows()).isEqualTo(1);
    }

    /** One emoji is one character to whoever types it, and two to Java. */
    @Test
    void charactersOfANameAreCountedAsPeopleCountThem() {
        String longest = "😀".repeat(ApiKeys.NAME_MAX);

        ApiKeys.Created created = at(START).create(longest, admin);
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class, () -> at(START).create(longest + "😀", admin));

        assertThat(row(created.key().getId())).containsEntry("name", longest);
        assertThat(refused).isNotNull();
    }

    @Test
    void twoKeysCanHaveTheSameName() {
        ApiKeys.Created first = at(START).create("ci", admin);
        ApiKeys.Created second = at(START).create("ci", admin);

        assertThat(rows()).isEqualTo(2);
        assertThat(first.secret()).isNotEqualTo(second.secret());
        assertThat(first.key().getId()).isNotEqualTo(second.key().getId());
    }

    /** A record prints its fields. This one is about to be printed by nobody, and still. */
    @Test
    void textOfANewKeyDoesNotShowTheKey() {
        ApiKeys.Created created = at(START).create("ci", admin);

        assertThat(created.toString())
                .contains(created.key().getId().toString())
                .doesNotContain(created.secret())
                .doesNotContain(created.secret().substring(11));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logSaysThatAKeyWasCreatedAndShowsNoMoreOfItThanItsFirstCharacters(CapturedOutput output) {
        ApiKeys.Created created = at(START).create("deploys of bo", admin);

        String prefix = created.secret().substring(0, 11);
        assertThat(output.getAll())
                .containsOnlyOnce(
                        "An API key was created: %s (id %s)"
                                .formatted(prefix, created.key().getId()))
                .doesNotContain(created.secret())
                .doesNotContain(created.secret().substring(11))
                .doesNotContain("deploys of bo");
    }

    // Finding the holder of a key

    @Test
    void keyLetsItsHolderIn() {
        ApiKeys.Created created = at(START).create("ci", admin);

        Optional<ApiKeyHolder> holder = at(START).find(created.secret());

        assertThat(holder).contains(new ApiKeyHolder(created.key().getId(), "ci"));
    }

    @Test
    void keyThatWasNeverCreatedLetsNobodyIn() {
        at(START).create("ci", admin);

        assertThat(at(START).find(ApiKeySecret.create())).isEmpty();
    }

    @Test
    void keyThatDiffersInItsLastCharacterLetsNobodyIn() {
        String secret = at(START).create("ci", admin).secret();
        String last = secret.endsWith("a") ? "b" : "a";

        assertThat(at(START).find(secret.substring(0, 45) + last)).isEmpty();
    }

    /**
     * Whoever has a copy of the table has hashes and first characters, and gets in with neither.
     */
    @Test
    void whatTheTableHoldsOfAKeyLetsNobodyIn() {
        ApiKeys.Created created = at(START).create("ci", admin);

        assertThat(at(START).find(created.key().getKeyHash())).isEmpty();
        assertThat(at(START).find(created.key().getPrefix())).isEmpty();
        assertThat(at(START).find(created.key().getId().toString())).isEmpty();
    }

    /** What cannot be a key costs no question to the database. */
    @ParameterizedTest
    @NullSource
    @ValueSource(
            strings = {
                "",
                "nonsense",
                "pf_short",
                "pf_aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3aB3-"
            })
    void textThatHasNotTheFormOfAKeyIsNotLookedUp(String text) {
        ApiKeyRepository untouched = mock(ApiKeyRepository.class);
        ApiKeys keys =
                new ApiKeys(
                        untouched, mock(UserRepository.class), Clock.fixed(START, ZoneOffset.UTC));

        assertThat(keys.find(text)).isEmpty();
        verifyNoInteractions(untouched);
    }

    @Test
    void keyGoesOnWorkingWhenTheUserWhoCreatedItIsGone() {
        ApiKeys.Created created = at(START).create("ci", admin);
        jdbc.sql("DELETE FROM users WHERE id = ?").param(admin).update();

        Optional<ApiKeyHolder> holder = at(START).find(created.secret());

        assertThat(holder).contains(new ApiKeyHolder(created.key().getId(), "ci"));
        assertThat(row(created.key().getId())).containsEntry("created_by", null);
    }

    // When a key was last used

    @Test
    void firstUseOfAKeyIsNoted() {
        ApiKeys.Created created = at(START).create("ci", admin);

        at(START.plusSeconds(5)).find(created.secret());

        assertThat(row(created.key().getId()))
                .containsEntry("last_used_at", Timestamp.from(START.plusSeconds(5)));
    }

    /** Noting every use would write to the database for every request of a program. */
    @ParameterizedTest
    @CsvSource({"PT0S, false", "PT1S, false", "PT59.999S, false", "PT1M, true", "PT1H, true"})
    void laterUseIsNotedOnceAMinuteHasPassed(Duration later, boolean noted) {
        ApiKeys.Created created = at(START).create("ci", admin);
        at(START).find(created.secret());

        Optional<ApiKeyHolder> holder = at(START.plus(later)).find(created.secret());

        Instant expected = noted ? START.plus(later) : START;
        assertThat(holder).as("the key lets its holder in either way").isPresent();
        assertThat(row(created.key().getId()))
                .containsEntry("last_used_at", Timestamp.from(expected));
        assertThat(ApiKeys.NOTED_EVERY).isEqualTo(MINUTE);
    }

    @Test
    void useOfOneKeyIsNotNotedForAnother() {
        ApiKeys.Created used = at(START).create("ci", admin);
        ApiKeys.Created unused = at(START).create("deploys", admin);

        at(START.plusSeconds(5)).find(used.secret());

        assertThat(row(unused.key().getId())).containsEntry("last_used_at", null);
    }

    @Test
    void attemptWithARevokedKeyIsNotNotedAsAUse() {
        ApiKeys.Created created = at(START).create("ci", admin);
        at(START).revoke(created.key().getId());

        at(START.plus(MINUTE)).find(created.secret());

        assertThat(row(created.key().getId())).containsEntry("last_used_at", null);
    }

    /**
     * A request reads its key, the key is revoked, and the request notes the use. If the note wrote
     * the row back as the request read it, the key would be in use again.
     */
    @Test
    void notingAUseLeavesARevocationAsItIs() {
        UUID id = at(START).create("ci", admin).key().getId();
        at(START.plusSeconds(1)).revoke(id);

        repository.noteUse(id, START.plusSeconds(2));

        assertThat(row(id))
                .containsEntry("revoked_at", Timestamp.from(START.plusSeconds(1)))
                .containsEntry("last_used_at", Timestamp.from(START.plusSeconds(2)))
                .containsEntry("name", "ci");
    }

    // Revoking a key

    @Test
    void revokedKeyLetsNobodyInAndStaysInTheTable() {
        ApiKeys.Created created = at(START).create("ci", admin);
        Map<String, Object> before = row(created.key().getId());

        boolean found = at(START.plusSeconds(9)).revoke(created.key().getId());

        Map<String, Object> after = row(created.key().getId());
        assertThat(found).isTrue();
        assertThat(at(START.plusSeconds(9)).find(created.secret())).isEmpty();
        assertThat(after).containsEntry("revoked_at", Timestamp.from(START.plusSeconds(9)));
        assertThat(after.entrySet())
                .as("nothing else about the key changes")
                .filteredOn(entry -> !entry.getKey().equals("revoked_at"))
                .containsExactlyInAnyOrderElementsOf(
                        before.entrySet().stream()
                                .filter(entry -> !entry.getKey().equals("revoked_at"))
                                .toList());
    }

    @Test
    void revokingAKeyTwiceIsFineAndKeepsTheTimeOfTheFirst() {
        UUID id = at(START).create("ci", admin).key().getId();
        at(START.plusSeconds(1)).revoke(id);

        boolean found = at(START.plusSeconds(60)).revoke(id);

        assertThat(found).isTrue();
        assertThat(row(id)).containsEntry("revoked_at", Timestamp.from(START.plusSeconds(1)));
    }

    @Test
    void thereIsNothingToRevokeUnderAnIdThatNoKeyHas() {
        UUID id = at(START).create("ci", admin).key().getId();

        boolean found = at(START).revoke(UUID.randomUUID());

        assertThat(found).isFalse();
        assertThat(row(id)).containsEntry("revoked_at", null);
    }

    @Test
    void revokingOneKeyLeavesTheOthersInUse() {
        ApiKeys.Created revoked = at(START).create("ci", admin);
        ApiKeys.Created kept = at(START).create("deploys", admin);

        at(START).revoke(revoked.key().getId());

        assertThat(at(START).find(kept.secret())).isPresent();
        assertThat(row(kept.key().getId())).containsEntry("revoked_at", null);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logSaysOnceThatAKeyWasRevoked(CapturedOutput output) {
        UUID id = at(START).create("ci", admin).key().getId();

        at(START).revoke(id);
        at(START).revoke(id);
        at(START).revoke(UUID.randomUUID());

        assertThat(output.getAll())
                .containsOnlyOnce("An API key was revoked")
                .containsOnlyOnce("An API key was revoked (id %s)".formatted(id));
    }

    // The list

    @Test
    void keysAreListedNewestFirstAndTheRevokedOnesToo() {
        UUID first = at(START).create("first", admin).key().getId();
        UUID second = at(START.plusSeconds(1)).create("second", admin).key().getId();
        UUID third = at(START.plusSeconds(2)).create("third", admin).key().getId();
        at(START.plusSeconds(3)).revoke(second);

        List<ApiKey> keys = at(START.plusSeconds(4)).list();

        assertThat(keys).extracting(ApiKey::getId).containsExactly(third, second, first);
        assertThat(keys).extracting(ApiKey::isRevoked).containsExactly(false, true, false);
        assertThat(keys.get(1).getRevokedAt()).isEqualTo(START.plusSeconds(3));
    }

    /** The ids are UUIDv7, which grow with time, so the order is the same on every reading. */
    @Test
    void keysOfTheSameMomentAreListedInTheOrderOfTheirIds() {
        UUID first = at(START).create("first", admin).key().getId();
        UUID second = at(START).create("second", admin).key().getId();
        UUID third = at(START).create("third", admin).key().getId();

        assertThat(at(START).list())
                .extracting(ApiKey::getId)
                .containsExactly(third, second, first);
    }

    @Test
    void listOfNoKeysIsEmpty() {
        assertThat(at(START).list()).isEmpty();
    }

    // Helpers

    private ApiKeys at(Instant time) {
        return new ApiKeys(repository, users, Clock.fixed(time, ZoneOffset.UTC));
    }

    private Map<String, Object> row(UUID id) {
        return jdbc.sql("SELECT * FROM api_keys WHERE id = ?").param(id).query().singleRow();
    }

    private long rows() {
        return jdbc.sql("SELECT count(*) FROM api_keys").query(Long.class).single();
    }
}
