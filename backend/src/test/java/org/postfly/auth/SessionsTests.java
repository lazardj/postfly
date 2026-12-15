package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Sessions over time. Each test moves the clock by making a {@link Sessions} that reads another
 * one. Like the application, these tests have no transaction around a call, so every call reads
 * what the database has. They commit their rows and clean up afterwards.
 */
@IntegrationTest
class SessionsTests {

    private static final Instant START = Instant.parse("2026-03-01T10:00:00Z");
    private static final String NO_SESSION = "kQ3uX0yJ8mVbT1cZr5nLw9dHs2fGa7pEoIiUuYyTtRr";

    @Autowired private SessionRepository repository;

    @Autowired private UserRepository users;

    @Autowired private JdbcClient jdbc;

    @Autowired private TestData data;

    private User ana;

    @BeforeEach
    void createTheUser() {
        data.deleteEverything();
        ana = users.saveAndFlush(new User("ana@example.test", "{argon2}not a real hash"));
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    @Test
    void sessionSignsItsUserIn() {
        String token = at(START).start(ana);

        Optional<SignedIn> signedIn = at(START).find(token);

        Map<String, Object> row = onlySession();
        assertThat(signedIn)
                .contains(new SignedIn(ana.getId(), "ana@example.test", (UUID) row.get("id")));
        assertThat(row)
                .containsEntry("user_id", ana.getId())
                .containsEntry("created_at", Timestamp.from(START))
                .containsEntry("last_seen_at", Timestamp.from(START))
                .containsEntry("expires_at", Timestamp.from(START.plus(Duration.ofDays(30))));
    }

    /** A copy of the table, from a backup for example, must not sign anyone in. */
    @Test
    void databaseHoldsTheHashOfTheTokenAndNotTheToken() {
        String token = at(START).start(ana);

        assertThat(SessionToken.hasTheForm(token)).isTrue();
        assertThat(onlySession())
                .containsEntry("token_hash", SessionToken.hash(token))
                .doesNotContainValue(token);
        assertThat(at(START).find(SessionToken.hash(token)))
                .as("the hash is not accepted in place of the token")
                .isEmpty();
    }

    @Test
    void everySessionHasATokenOfItsOwn() {
        String first = at(START).start(ana);
        String second = at(START).start(ana);

        assertThat(first).isNotEqualTo(second);
        assertThat(at(START).find(first)).isPresent();
        assertThat(at(START).find(second)).isPresent();
        assertThat(at(START).find(first).orElseThrow().sessionId())
                .isNotEqualTo(at(START).find(second).orElseThrow().sessionId());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {NO_SESSION, "not a token", "' OR 1=1 --"})
    void whatIsNotTheTokenOfASessionSignsNobodyIn(String token) {
        at(START).start(ana);

        assertThat(at(START).find(token)).isEmpty();
        assertThat(sessionCount()).as("the session of ana is still there").isEqualTo(1);
    }

    @Test
    void sessionThatIsUsedLastsThirtyDaysAndNoLonger() {
        String token = at(START).start(ana);

        for (int day : new int[] {6, 12, 18, 24}) {
            assertThat(after(Duration.ofDays(day)).find(token)).as("day " + day).isPresent();
        }
        assertThat(after(Duration.ofDays(30).minusSeconds(1)).find(token)).isPresent();
        assertThat(after(Duration.ofDays(30)).find(token)).isEmpty();
        assertThat(sessionCount()).as("a session that has ended is deleted").isZero();
    }

    @Test
    void sessionThatNobodyUsesEndsAfterSevenDays() {
        String used = at(START).start(ana);
        String unused = at(START).start(ana);

        assertThat(after(Duration.ofDays(7).minusSeconds(1)).find(used)).isPresent();
        assertThat(after(Duration.ofDays(7)).find(unused)).isEmpty();

        assertThat(sessionCount()).isEqualTo(1);
        assertThat(after(Duration.ofDays(7)).find(used)).isPresent();
        assertThat(after(Duration.ofDays(1)).find(unused))
                .as("it does not come back, whatever the clock says")
                .isEmpty();
    }

    /** Otherwise every request of the web app would write to the database. */
    @Test
    void useIsNotedOnceAMinuteAtMost() {
        String token = at(START).start(ana);

        after(Duration.ofSeconds(59)).find(token);
        assertThat(onlySession()).containsEntry("last_seen_at", Timestamp.from(START));

        after(Duration.ofSeconds(60)).find(token);
        Instant noted = START.plusSeconds(60);
        assertThat(onlySession()).containsEntry("last_seen_at", Timestamp.from(noted));

        after(Duration.ofSeconds(119)).find(token);
        assertThat(onlySession()).containsEntry("last_seen_at", Timestamp.from(noted));

        after(Duration.ofSeconds(120)).find(token);
        assertThat(onlySession())
                .containsEntry("last_seen_at", Timestamp.from(START.plusSeconds(120)))
                .containsEntry("created_at", Timestamp.from(START))
                .containsEntry("expires_at", Timestamp.from(START.plus(Duration.ofDays(30))));
    }

    @Test
    void endedSessionSignsNobodyInAndTheOthersGoOn() {
        String ended = at(START).start(ana);
        String other = at(START).start(ana);

        at(START).end(ended);

        assertThat(at(START).find(ended)).isEmpty();
        assertThat(at(START).find(other)).isPresent();
        assertThat(sessionCount()).isEqualTo(1);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {NO_SESSION, "not a token"})
    void endingWhatIsNotASessionDoesNothing(String token) {
        at(START).start(ana);

        assertThatCode(() -> at(START).end(token)).doesNotThrowAnyException();

        assertThat(sessionCount()).isEqualTo(1);
    }

    /** Nobody comes back with the token of a session that has ended, so nothing else deletes it. */
    @Test
    void startOfASessionClearsAwayTheOnesThatHaveEnded() {
        String ranOut = at(START).start(ana);
        String unused = after(Duration.ofDays(20)).start(ana);
        String alive = after(Duration.ofDays(25)).start(ana);
        Sessions later = after(Duration.ofDays(30));

        String started = later.start(ana);

        assertThat(sessionCount()).isEqualTo(2);
        assertThat(later.find(alive)).isPresent();
        assertThat(later.find(started)).isPresent();
        assertThat(later.find(ranOut)).isEmpty();
        assertThat(later.find(unused)).isEmpty();
    }

    @Test
    void startOfASessionLeavesTheOnesThatAreStillGoodAlone() {
        String almostOver = at(START).start(ana);
        for (int day : new int[] {6, 12, 18, 24}) {
            after(Duration.ofDays(day)).find(almostOver);
        }

        after(Duration.ofDays(30).minusSeconds(1)).start(ana);

        assertThat(sessionCount()).isEqualTo(2);
    }

    /** A sign-out in another tab can delete the session between the look and the note. */
    /** At that moment the session stops signing its user in, so that is when it can go. */
    @Test
    void startOfASessionClearsAwayASessionAtTheVeryMomentItEnds() {
        String inUse = at(START).start(ana);
        for (int day : new int[] {6, 12, 18, 24}) {
            after(Duration.ofDays(day)).find(inUse);
        }

        String started = after(Duration.ofDays(30)).start(ana);

        assertThat(onlySession()).containsEntry("token_hash", SessionToken.hash(started));
    }

    @Test
    void startOfASessionClearsAwayASessionAtTheVeryMomentItsSevenDaysAreUp() {
        at(START).start(ana);

        String started = after(Duration.ofDays(7)).start(ana);

        assertThat(onlySession()).containsEntry("token_hash", SessionToken.hash(started));
    }

    @Test
    void notingTheUseOfASessionThatIsGoneIsNoFault() {
        assertThatCode(() -> repository.noteUse(UUID.randomUUID(), START))
                .doesNotThrowAnyException();
    }

    @Test
    void sessionIsOverAtTheVeryMomentItEndsAndWhenTheSevenDaysAreUp() {
        Session session = new Session(ana, "hash", START, START.plus(Duration.ofDays(30)));
        Duration week = Duration.ofDays(7);

        assertThat(session.isValidAt(START, week)).isTrue();
        assertThat(session.isValidAt(START.plus(week).minusNanos(1), week)).isTrue();
        assertThat(session.isValidAt(START.plus(week), week)).isFalse();
        assertThat(session.isValidAt(START.plus(Duration.ofDays(30)), Duration.ofDays(99)))
                .isFalse();
        assertThat(
                        session.isValidAt(
                                START.plus(Duration.ofDays(30)).minusNanos(1), Duration.ofDays(99)))
                .isTrue();
    }

    private Sessions at(Instant time) {
        return new Sessions(repository, Clock.fixed(time, ZoneOffset.UTC));
    }

    private Sessions after(Duration sinceTheStart) {
        return at(START.plus(sinceTheStart));
    }

    private Map<String, Object> onlySession() {
        return jdbc.sql("SELECT * FROM sessions").query().singleRow();
    }

    private long sessionCount() {
        return jdbc.sql("SELECT count(*) FROM sessions").query(Long.class).single();
    }
}
