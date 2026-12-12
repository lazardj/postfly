package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.delivery.AttemptRecorder.Recording;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class AttemptRecorderTests {

    private static final Duration MARGIN = Duration.ofSeconds(30);
    private static final DeliveryOutcome SUCCEEDED = new DeliveryOutcome.Succeeded();
    private static final DeliveryOutcome FAILED = new DeliveryOutcome.Failed();

    /** What a zero character is stored as: U+FFFD, the replacement character. */
    private static final String GONE = String.valueOf((char) 0xFFFD);

    @Autowired private AttemptRecorder recorder;

    @Autowired private DeliveryRepository deliveries;

    @Autowired private DeliveryAttemptRepository attempts;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private EntityManager entityManager;

    @Test
    void answerThatDeliversIsStoredAndTheDeliveryIsDone() {
        Delivery claimed = claimedDelivery();
        List<Header> headers =
                List.of(
                        new Header("Content-Type", "text/plain; charset=utf-8"),
                        new Header("Set-Cookie", "a=1"),
                        new Header("set-cookie", "b=2"));

        Recording recording =
                recorder.record(
                        claimed, new AttemptResult.Response(200, headers, "ok ✓", 87), SUCCEEDED);

        assertThat(recording).isEqualTo(Recording.STORED);
        DeliveryAttempt attempt = onlyAttempt(claimed);
        assertThat(attempt.getAttemptNumber()).isEqualTo(1);
        assertThat(attempt.getStatusCode()).isEqualTo(200);
        assertThat(attempt.getDurationMs()).isEqualTo(87);
        assertThat(attempt.getResponseHeaders()).containsExactlyElementsOf(headers);
        assertThat(attempt.getResponseSnippet()).isEqualTo("ok ✓");
        assertThat(attempt.getError()).isNull();
        assertThat(attempt.getAttemptedAt()).isEqualTo(databaseNow());
        Delivery delivery = deliveries.findById(claimed.getId()).orElseThrow();
        assertThat(delivery.getState()).isEqualTo(DeliveryState.SUCCEEDED);
        assertThat(delivery.getLastStatus()).isEqualTo(200);
        assertThat(delivery.getLastError()).isNull();
        assertThat(delivery.getLockedUntil()).isNull();
        assertThat(delivery.getNextAttemptAt()).isNull();
    }

    @Test
    void answerToRetryIsStoredAndTheDeliveryIsDueAfterTheDelay() {
        Delivery claimed = claimedDelivery();
        AttemptResult unavailable =
                new AttemptResult.Response(
                        503, List.of(new Header("Retry-After", "30")), "try later", 12);

        Recording recording =
                recorder.record(
                        claimed, unavailable, new DeliveryOutcome.Retry(Duration.ofSeconds(30)));

        assertThat(recording).isEqualTo(Recording.STORED);
        DeliveryAttempt attempt = onlyAttempt(claimed);
        assertThat(attempt.getStatusCode()).isEqualTo(503);
        assertThat(attempt.getResponseSnippet()).isEqualTo("try later");
        assertThat(attempt.getError()).isNull();
        Delivery delivery = deliveries.findById(claimed.getId()).orElseThrow();
        assertThat(delivery.getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(delivery.getNextAttemptAt()).isEqualTo(databaseNow().plusSeconds(30));
        assertThat(delivery.getLastStatus()).isEqualTo(503);
        assertThat(delivery.getLastError()).isNull();
    }

    @Test
    void attemptWithoutAnAnswerIsStoredWithWhatWentWrong() {
        Delivery claimed = claimedDelivery();
        AttemptResult timeout = new AttemptResult.Failure("Timed out after 10000 ms", true, 10_004);

        Recording recording =
                recorder.record(
                        claimed, timeout, new DeliveryOutcome.Retry(Duration.ofSeconds(10)));

        assertThat(recording).isEqualTo(Recording.STORED);
        DeliveryAttempt attempt = onlyAttempt(claimed);
        assertThat(attempt.getStatusCode()).isNull();
        assertThat(attempt.getDurationMs()).isEqualTo(10_004);
        assertThat(attempt.getResponseHeaders()).isNull();
        assertThat(attempt.getResponseSnippet()).isNull();
        assertThat(attempt.getError()).isEqualTo("Timed out after 10000 ms");
        Delivery delivery = deliveries.findById(claimed.getId()).orElseThrow();
        assertThat(delivery.getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(delivery.getLastStatus()).isNull();
        assertThat(delivery.getLastError()).isEqualTo("Timed out after 10000 ms");
    }

    @Test
    void attemptThatSentNothingIsStoredWithoutADuration() {
        Delivery claimed = claimedDelivery();
        AttemptResult blocked = new AttemptResult.Failure("The address is blocked", false, null);

        assertThat(recorder.record(claimed, blocked, FAILED)).isEqualTo(Recording.STORED);

        DeliveryAttempt attempt = onlyAttempt(claimed);
        assertThat(attempt.getDurationMs()).isNull();
        assertThat(attempt.getError()).isEqualTo("The address is blocked");
        Delivery delivery = deliveries.findById(claimed.getId()).orElseThrow();
        assertThat(delivery.getState()).isEqualTo(DeliveryState.FAILED);
        assertThat(delivery.getLastError()).isEqualTo("The address is blocked");
        assertThat(delivery.getNextAttemptAt()).isNull();
    }

    @Test
    void answerThatFailsTheDeliveryIsStored() {
        Delivery claimed = claimedDelivery();

        recorder.record(claimed, new AttemptResult.Response(404, List.of(), "no", 5), FAILED);

        assertThat(onlyAttempt(claimed).getStatusCode()).isEqualTo(404);
        Delivery delivery = deliveries.findById(claimed.getId()).orElseThrow();
        assertThat(delivery.getState()).isEqualTo(DeliveryState.FAILED);
        assertThat(delivery.getLastStatus()).isEqualTo(404);
        assertThat(delivery.getLastError()).isNull();
    }

    @Test
    void answerWithoutBodyOrHeadersIsStoredAsSuch() {
        Delivery claimed = claimedDelivery();

        recorder.record(claimed, new AttemptResult.Response(204, List.of(), null, 5), SUCCEEDED);

        DeliveryAttempt attempt = onlyAttempt(claimed);
        assertThat(attempt.getResponseHeaders()).as("an answer without headers").isEmpty();
        assertThat(attempt.getResponseSnippet()).isNull();
    }

    @Test
    void everyAttemptOfADeliveryIsKeptUnderItsNumber() {
        Delivery first = claimedDelivery();
        recorder.record(
                first,
                new AttemptResult.Failure("Connection refused", true, 3),
                new DeliveryOutcome.Retry(Duration.ZERO));
        Delivery second = claimDue(10, MARGIN).getFirst();
        recorder.record(
                second,
                new AttemptResult.Response(502, List.of(), "bad gateway", 40),
                new DeliveryOutcome.Retry(Duration.ZERO));
        Delivery third = claimDue(10, MARGIN).getFirst();

        recorder.record(third, new AttemptResult.Response(200, List.of(), "ok", 25), SUCCEEDED);

        assertThat(attempts.findByDeliveryId(first.getId()))
                .extracting(
                        DeliveryAttempt::getAttemptNumber,
                        DeliveryAttempt::getStatusCode,
                        DeliveryAttempt::getError)
                .containsExactly(
                        tuple(1, null, "Connection refused"),
                        tuple(2, 502, null),
                        tuple(3, 200, null));
        Delivery delivery = deliveries.findById(first.getId()).orElseThrow();
        assertThat(delivery.getState()).isEqualTo(DeliveryState.SUCCEEDED);
        assertThat(delivery.getAttemptCount()).isEqualTo(3);
    }

    @Test
    void resultThatComesAfterTheClaimRanOutIsKeptButDoesNotChangeTheDelivery() {
        Delivery first = claimedDelivery();
        // The claim runs out, the delivery goes back in the queue and is claimed again.
        jdbc.sql("UPDATE deliveries SET state = 'RETRYING', next_attempt_at = now() WHERE id = ?")
                .param(first.getId())
                .update();
        Delivery second = claimDue(10, MARGIN).getFirst();
        assertThat(second.getAttemptCount()).isEqualTo(2);
        Map<String, Object> secondClaim = data.deliveryRow(first.getId());

        Recording recording =
                recorder.record(
                        first, new AttemptResult.Response(200, List.of(), "ok", 65_000), SUCCEEDED);

        assertThat(recording).isEqualTo(Recording.CLAIM_LOST);
        DeliveryAttempt attempt = onlyAttempt(first);
        assertThat(attempt.getAttemptNumber())
                .as("the attempt was made, so it is kept")
                .isEqualTo(1);
        assertThat(attempt.getStatusCode()).isEqualTo(200);
        assertThat(data.deliveryRow(first.getId()))
                .as("the second claim goes on undisturbed")
                .isEqualTo(secondClaim);
    }

    @Test
    void resultForADeliveryBackInTheQueueDoesNotChangeItEither() {
        Delivery claimed = claimedDelivery();
        jdbc.sql("UPDATE deliveries SET state = 'RETRYING', next_attempt_at = now() WHERE id = ?")
                .param(claimed.getId())
                .update();
        Map<String, Object> waiting = data.deliveryRow(claimed.getId());

        Recording recording =
                recorder.record(claimed, new AttemptResult.Response(500, List.of(), "", 9), FAILED);

        assertThat(recording).isEqualTo(Recording.CLAIM_LOST);
        assertThat(attempts.findByDeliveryId(claimed.getId())).hasSize(1);
        assertThat(data.deliveryRow(claimed.getId())).isEqualTo(waiting);
    }

    @Test
    void resultForADeliveryThatWasDeletedIsDropped() {
        Delivery claimed = claimedDelivery();
        jdbc.sql("DELETE FROM events WHERE id = ?").param(claimed.getEvent().getId()).update();

        Recording recording =
                recorder.record(
                        claimed, new AttemptResult.Response(200, List.of(), "ok", 9), SUCCEEDED);

        assertThat(recording).isEqualTo(Recording.DELIVERY_GONE);
        assertThat(countAllAttempts()).isZero();
    }

    @Test
    void deliveryCannotSucceedWithoutAnAnswer() {
        Delivery claimed = claimedDelivery();
        AttemptResult timeout = new AttemptResult.Failure("Timed out", true, 10_000);
        Map<String, Object> before = data.deliveryRow(claimed.getId());

        assertThatThrownBy(() -> recorder.record(claimed, timeout, SUCCEEDED))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(countAllAttempts()).isZero();
        assertThat(data.deliveryRow(claimed.getId())).isEqualTo(before);
    }

    @Test
    void longBodyIsCutToTwoKilobytes() {
        Delivery claimed = claimedDelivery();
        String body = "0123456789abcdef".repeat(200);

        recorder.record(claimed, new AttemptResult.Response(500, List.of(), body, 9), FAILED);

        assertThat(onlyAttempt(claimed).getResponseSnippet())
                .hasSize(2048)
                .isEqualTo(body.substring(0, 2048));
    }

    @Test
    void bodyOfExactlyTwoKilobytesIsKeptWhole() {
        Delivery claimed = claimedDelivery();
        String body = "x".repeat(2048);

        recorder.record(claimed, new AttemptResult.Response(500, List.of(), body, 9), FAILED);

        assertThat(onlyAttempt(claimed).getResponseSnippet()).isEqualTo(body);
    }

    @Test
    void cutDoesNotLeaveHalfACharacter() {
        Delivery claimed = claimedDelivery();
        // The emoji takes two chars, and the cut would fall between them.
        String body = "x".repeat(2047) + "🙂" + "y".repeat(50);

        recorder.record(claimed, new AttemptResult.Response(500, List.of(), body, 9), FAILED);

        assertThat(onlyAttempt(claimed).getResponseSnippet()).isEqualTo("x".repeat(2047));
    }

    @Test
    void characterOfTwoCharsThatFitsIsKept() {
        Delivery claimed = claimedDelivery();
        String body = "x".repeat(2046) + "🙂" + "y".repeat(50);

        recorder.record(claimed, new AttemptResult.Response(500, List.of(), body, 9), FAILED);

        assertThat(onlyAttempt(claimed).getResponseSnippet()).isEqualTo("x".repeat(2046) + "🙂");
    }

    @Test
    void zeroCharactersInAnAnswerDoNotStopItFromBeingStored() {
        Delivery claimed = claimedDelivery();
        AttemptResult binary =
                new AttemptResult.Response(
                        500,
                        List.of(new Header("X-Odd\u0000Name", "a\u0000b")),
                        "PK\u0000\u0000 binary \u0000",
                        9);

        assertThat(recorder.record(claimed, binary, FAILED)).isEqualTo(Recording.STORED);

        DeliveryAttempt attempt = onlyAttempt(claimed);
        assertThat(attempt.getResponseSnippet()).isEqualTo("PK" + GONE + GONE + " binary " + GONE);
        assertThat(attempt.getResponseHeaders())
                .containsExactly(new Header("X-Odd" + GONE + "Name", "a" + GONE + "b"));
    }

    @Test
    void zeroCharacterInAnErrorDoesNotStopItFromBeingStored() {
        Delivery claimed = claimedDelivery();
        AttemptResult odd = new AttemptResult.Failure("Bad host \u0000 name", false, null);

        assertThat(recorder.record(claimed, odd, FAILED)).isEqualTo(Recording.STORED);

        assertThat(onlyAttempt(claimed).getError()).isEqualTo("Bad host " + GONE + " name");
        assertThat(deliveries.findById(claimed.getId()).orElseThrow().getLastError())
                .isEqualTo("Bad host " + GONE + " name");
    }

    @Test
    void longErrorIsCutForTheAttemptAndForTheDelivery() {
        Delivery claimed = claimedDelivery();
        String error = "e".repeat(5_000);

        recorder.record(
                claimed,
                new AttemptResult.Failure(error, true, 9),
                new DeliveryOutcome.Retry(Duration.ofSeconds(1)));

        assertThat(onlyAttempt(claimed).getError()).isEqualTo("e".repeat(1000));
        assertThat(deliveries.findById(claimed.getId()).orElseThrow().getLastError())
                .isEqualTo("e".repeat(1000));
    }

    @Test
    void headersAreKeptFromTheFirstOnForAsLongAsTheyFit() {
        Delivery claimed = claimedDelivery();
        List<Header> headers = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            // 4 chars of name and 996 of value: 1000 for each header.
            headers.add(new Header("X-%02d".formatted(i), String.valueOf(i % 10).repeat(996)));
        }

        recorder.record(claimed, new AttemptResult.Response(200, headers, null, 9), SUCCEEDED);

        assertThat(onlyAttempt(claimed).getResponseHeaders())
                .as("8192 chars is room for eight of them")
                .containsExactlyElementsOf(headers.subList(0, 8));
    }

    @Test
    void headersThatFitExactlyAreAllKept() {
        Delivery claimed = claimedDelivery();
        List<Header> headers =
                List.of(new Header("A", "a".repeat(4095)), new Header("B", "b".repeat(4095)));

        recorder.record(claimed, new AttemptResult.Response(200, headers, null, 9), SUCCEEDED);

        assertThat(onlyAttempt(claimed).getResponseHeaders()).containsExactlyElementsOf(headers);
    }

    @Test
    void oneHeaderThatIsTooLongLeavesNone() {
        Delivery claimed = claimedDelivery();
        List<Header> headers =
                List.of(new Header("X-Huge", "h".repeat(9000)), new Header("X-Small", "s"));

        recorder.record(claimed, new AttemptResult.Response(200, headers, null, 9), SUCCEEDED);

        assertThat(onlyAttempt(claimed).getResponseHeaders()).isEmpty();
    }

    /** A delivery that has just been claimed for its first attempt. */
    private Delivery claimedDelivery() {
        Source source = data.source("s-" + UUID.randomUUID());
        Delivery pending =
                data.delivery(data.event(source), data.connection(source, data.destination()));
        Delivery claimed = claimDue(10, MARGIN).getFirst();
        assertThat(claimed.getId()).isEqualTo(pending.getId());
        return claimed;
    }

    /**
     * Claims as a worker does: with nothing that Hibernate has read before. A delivery that this
     * test's transaction has already read would come back as it was read then.
     */
    private List<Delivery> claimDue(int limit, Duration leaseMargin) {
        entityManager.clear();
        return deliveries.claimDue(limit, leaseMargin, Map.of());
    }

    /** The one attempt of the delivery, read from the database and not from memory. */
    private DeliveryAttempt onlyAttempt(Delivery delivery) {
        entityManager.clear();
        List<DeliveryAttempt> found = attempts.findByDeliveryId(delivery.getId());
        assertThat(found).hasSize(1);
        return found.getFirst();
    }

    private long countAllAttempts() {
        return jdbc.sql("SELECT count(*) FROM delivery_attempts").query(Long.class).single();
    }

    /** The database's now(), which stays the same for the whole test transaction. */
    private Instant databaseNow() {
        return jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
    }
}
