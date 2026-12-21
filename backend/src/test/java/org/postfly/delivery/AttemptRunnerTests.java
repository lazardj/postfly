package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.postfly.StubDestination.answer;
import static org.postfly.StubDestination.never;
import static org.postfly.StubDestination.status;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.postfly.IntegrationTest;
import org.postfly.LogLines;
import org.postfly.StubDestination;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.connections.Connection;
import org.postfly.connections.ConnectionRepository;
import org.postfly.crypto.SecretCipher;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
import org.postfly.destinations.guard.HostResolver;
import org.postfly.destinations.guard.TestGuards;
import org.postfly.events.Event;
import org.postfly.logging.LogContext;
import org.postfly.sources.Source;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * One attempt of a claimed delivery from start to end, against a destination on this machine: what
 * is sent, and what the answer makes of the delivery.
 *
 * <p>The worker runs an attempt without a transaction around it, so these tests have none either.
 * They commit their rows and clean up afterwards.
 */
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class AttemptRunnerTests {

    private static final byte[] BODY = "{\"type\": \"test\"}".getBytes(StandardCharsets.UTF_8);

    @Autowired private DeliveryRepository deliveries;

    @Autowired private DeliveryMetrics metrics;

    @Autowired private MeterRegistry meters;

    @Autowired private DeliveryAttemptRepository attempts;

    @Autowired private DeliverySender sender;

    @Autowired private AttemptRecorder recorder;

    @Autowired private ConnectionRepository connections;

    @Autowired private DestinationRepository destinations;

    @Autowired private SecretCipher cipher;

    @Autowired private Clock clock;

    @Autowired private DataSource dataSource;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    private final StubDestination stub = new StubDestination();
    private final List<AutoCloseable> toClose = new ArrayList<>(List.of(stub));

    /** Waits exactly as long as the schedule says: its roll is the middle of the jitter. */
    private AttemptRunner runner;

    private Source source;
    private Destination destination;
    private Connection connection;

    @BeforeEach
    void setUp() {
        runner = new AttemptRunner(deliveries, sender, recorder, metrics, clock, () -> 0.5);
        source = data.source("orders");
        destination = data.destination(stub.url("/hooks"));
        connection = data.connection(source, destination);
    }

    @AfterEach
    void cleanUp() throws Exception {
        for (AutoCloseable closeable : toClose) {
            closeable.close();
        }
        data.deleteEverything();
    }

    // What the answer makes of the delivery

    @Test
    void deliveryIsDeliveredWhenTheDestinationAnswersWith2xx() {
        stub.answer(answer(200, "thanks", new Header("X-Request-Id", "r-1")));
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));

        Delivery after = find(delivery);
        assertThat(after.getState()).isEqualTo(DeliveryState.SUCCEEDED);
        assertThat(after.getAttemptCount()).isEqualTo(1);
        assertThat(after.getLastStatus()).isEqualTo(200);
        assertThat(after.getLastError()).isNull();
        assertThat(after.getNextAttemptAt()).isNull();
        assertThat(after.getLockedUntil()).isNull();
        DeliveryAttempt attempt = attempts.findByDeliveryId(delivery.getId()).getFirst();
        assertThat(attempt.getAttemptNumber()).isEqualTo(1);
        assertThat(attempt.getStatusCode()).isEqualTo(200);
        assertThat(attempt.getResponseSnippet()).isEqualTo("thanks");
        assertThat(attempt.getResponseHeaders()).contains(new Header("X-Request-Id", "r-1"));
        assertThat(attempt.getError()).isNull();
    }

    @Test
    void destinationGetsTheBodyByteForByteAndTheHeadersOfPostfly() {
        byte[] body = new byte[300];
        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) i;
        }
        Event event =
                data.event(
                        source,
                        "PUT",
                        List.of(new Header("Content-Type", "application/octet-stream")),
                        body);
        Delivery delivery = data.delivery(event, connection);

        runner.run(data.claim(delivery.getId()));

        StubDestination.Request request = stub.request();
        assertThat(request.method()).isEqualTo("PUT");
        assertThat(request.target()).isEqualTo("/hooks");
        assertThat(request.body()).isEqualTo(body);
        assertThat(request.header("Content-Type")).isEqualTo("application/octet-stream");
        assertThat(request.header("Postfly-Event-Id")).isEqualTo(event.getId().toString());
        assertThat(request.header("Postfly-Delivery-Id")).isEqualTo(delivery.getId().toString());
        assertThat(request.header("Postfly-Attempt")).isEqualTo("1");
        assertThat(request.header("Idempotency-Key"))
                .isEqualTo(event.getId() + ":" + connection.getId());
    }

    @Test
    void deliveryIsTriedAgainAfter500AndDeliveredThen() {
        stub.answer(answer(500, "down for a moment"), status(204));
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));

        Delivery waiting = find(delivery);
        assertThat(waiting.getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(waiting.getLastStatus()).isEqualTo(500);
        assertThat(waitOf(delivery)).as("the first wait of the schedule").hasSeconds(10);

        makeDue(delivery);
        runner.run(data.claim(delivery.getId()));

        Delivery after = find(delivery);
        assertThat(after.getState()).isEqualTo(DeliveryState.SUCCEEDED);
        assertThat(after.getAttemptCount()).isEqualTo(2);
        assertThat(after.getLastStatus()).isEqualTo(204);
        assertThat(attempts.findByDeliveryId(delivery.getId()))
                .extracting(DeliveryAttempt::getAttemptNumber, DeliveryAttempt::getStatusCode)
                .containsExactly(tuple(1, 500), tuple(2, 204));
    }

    @Test
    void everyAttemptOfADeliveryHasTheSameIdempotencyKeyAndItsOwnNumber() {
        stub.answer(status(503), status(503), status(200));
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));
        makeDue(delivery);
        runner.run(data.claim(delivery.getId()));
        makeDue(delivery);
        runner.run(data.claim(delivery.getId()));

        List<StubDestination.Request> requests = stub.requests();
        assertThat(requests).hasSize(3);
        assertThat(requests)
                .extracting(request -> request.header("Postfly-Attempt"))
                .containsExactly("1", "2", "3");
        assertThat(requests)
                .extracting(request -> request.header("Idempotency-Key"))
                .containsOnly(delivery.getEvent().getId() + ":" + connection.getId());
        assertThat(requests)
                .extracting(request -> request.header("Postfly-Delivery-Id"))
                .containsOnly(delivery.getId().toString());
        assertThat(requests).extracting(StubDestination.Request::body).containsOnly(BODY);
    }

    @Test
    void deliveryFailsAfter400WithoutAnotherTry() {
        stub.answer(answer(400, "bad request"));
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));

        Delivery after = find(delivery);
        assertThat(after.getState()).isEqualTo(DeliveryState.FAILED);
        assertThat(after.getLastStatus()).isEqualTo(400);
        assertThat(after.getNextAttemptAt()).isNull();
        assertThat(attempts.findByDeliveryId(delivery.getId())).hasSize(1);
        assertThat(deliveries.claimDue(10, Duration.ofSeconds(30), Map.of()))
                .as("never due again")
                .isEmpty();
    }

    @Test
    void deliveryIsTriedAgainAfter400WhenThePolicyOfTheConnectionSaysSo() {
        policy("{\"retryOn4xx\": true}");
        stub.answer(status(400));
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));

        assertThat(find(delivery).getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(waitOf(delivery)).hasSeconds(10);
    }

    @Test
    void deliveryIsTriedAgainAfterATimeout() {
        destination.setTimeoutMs(200);
        destinations.saveAndFlush(destination);
        stub.answer(never());
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));

        Delivery after = find(delivery);
        assertThat(after.getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(after.getLastStatus()).isNull();
        assertThat(after.getLastError()).isEqualTo("The destination did not answer within 200 ms.");
        assertThat(waitOf(delivery)).hasSeconds(10);
        DeliveryAttempt attempt = attempts.findByDeliveryId(delivery.getId()).getFirst();
        assertThat(attempt.getStatusCode()).isNull();
        assertThat(attempt.getError()).isEqualTo("The destination did not answer within 200 ms.");
    }

    @Test
    void deliveryIsTriedAgainWhenTheDestinationCannotBeReached() {
        stub.close();
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));

        Delivery after = find(delivery);
        assertThat(after.getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(after.getLastError()).startsWith("The request failed: ");
    }

    @Test
    void waitThatTheDestinationAsksForIsKept() {
        stub.answer(answer(503, "", new Header("Retry-After", "25")));
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));

        assertThat(find(delivery).getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(waitOf(delivery))
                .as("longer than the 10 seconds of the schedule")
                .hasSeconds(25);
    }

    @Test
    void waitThatTheDestinationAsksForIsKeptUpToFourTimesTheWaitOfTheSchedule() {
        stub.answer(answer(429, "", new Header("Retry-After", "3600")));
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));

        assertThat(waitOf(delivery)).hasSeconds(40);
    }

    /** A date in {@code Retry-After} is a wait from now on, and now is what the clock says. */
    @Test
    void dateThatTheDestinationAsksToWaitForIsMeasuredByTheClock() {
        Instant now = Instant.parse("2030-01-01T12:00:00Z");
        AttemptRunner at2030 =
                new AttemptRunner(
                        deliveries,
                        sender,
                        recorder,
                        metrics,
                        Clock.fixed(now, ZoneOffset.UTC),
                        () -> 0.5);
        String in20Seconds =
                DateTimeFormatter.RFC_1123_DATE_TIME.format(
                        now.plusSeconds(20).atOffset(ZoneOffset.UTC));
        stub.answer(answer(503, "", new Header("Retry-After", in20Seconds)));
        Delivery delivery = delivery();

        at2030.run(data.claim(delivery.getId()));

        assertThat(waitOf(delivery)).hasSeconds(20);
    }

    @Test
    void deliveryFailsWhenItsAttemptsAreUsedUp() {
        policy("{\"maxAttempts\": 2}");
        stub.answer(status(500), status(500));
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));
        assertThat(find(delivery).getState()).isEqualTo(DeliveryState.RETRYING);

        makeDue(delivery);
        runner.run(data.claim(delivery.getId()));

        Delivery after = find(delivery);
        assertThat(after.getState()).isEqualTo(DeliveryState.FAILED);
        assertThat(after.getAttemptCount()).isEqualTo(2);
        assertThat(after.getLastStatus()).isEqualTo(500);
        assertThat(after.getNextAttemptAt()).isNull();
        assertThat(attempts.findByDeliveryId(delivery.getId())).hasSize(2);
    }

    @Test
    void deliveryToAnAddressThatPostflyMayNotSendToFailsWithoutAnotherTry() throws Exception {
        DeliverySender publicOnly =
                new DeliverySender(TestGuards.guard(false, HostResolver.system()), cipher, clock);
        toClose.add(publicOnly);
        AttemptRunner guarded = new AttemptRunner(deliveries, publicOnly, recorder, metrics, clock);
        Delivery delivery = delivery();

        guarded.run(data.claim(delivery.getId()));

        Delivery after = find(delivery);
        assertThat(after.getState()).isEqualTo(DeliveryState.FAILED);
        assertThat(after.getLastError())
                .startsWith("127.0.0.1 is ")
                .endsWith("POSTFLY_DESTINATIONS_ALLOW_PRIVATE is false.");
        assertThat(stub.requests()).isEmpty();
        assertThat(stub.connections()).isZero();
    }

    // What the metrics count

    @Test
    void attemptIsCountedByTheStateThatItLeavesTheDeliveryIn() {
        stub.answer(answer(500, "down for a moment"), status(204));
        Delivery delivery = delivery();
        Counted before = counted();

        runner.run(data.claim(delivery.getId()));
        makeDue(delivery);
        runner.run(data.claim(delivery.getId()));

        assertThat(counted().minus(before)).isEqualTo(new Counted(1, 1, 0, 2));
    }

    @Test
    void attemptAfterWhichTheDeliveryFailsIsCountedAsFailed() {
        stub.answer(answer(400, "bad request"));
        Delivery delivery = delivery();
        Counted before = counted();

        runner.run(data.claim(delivery.getId()));

        assertThat(counted().minus(before)).isEqualTo(new Counted(0, 0, 1, 1));
    }

    /** It ended before Postfly reached out, so it took no time that says anything. */
    @Test
    void attemptToAnAddressThatPostflyMayNotSendToHasNoDuration() {
        DeliverySender publicOnly =
                new DeliverySender(TestGuards.guard(false, HostResolver.system()), cipher, clock);
        toClose.add(publicOnly);
        AttemptRunner guarded = new AttemptRunner(deliveries, publicOnly, recorder, metrics, clock);
        Delivery delivery = delivery();
        Counted before = counted();

        guarded.run(data.claim(delivery.getId()));

        assertThat(counted().minus(before)).isEqualTo(new Counted(0, 0, 1, 0));
    }

    /** The delivery is in the state that the claim that ran out left it in. */
    @Test
    void attemptThatEndsAfterItsClaimRanOutCountsNoState() {
        Delivery delivery = delivery();
        stub.answer(out -> {
            jdbc.sql(
                            """
                            UPDATE deliveries
                            SET state = 'RETRYING', locked_until = NULL,
                                next_attempt_at = now() + interval '1 hour'
                            WHERE id = ?
                            """)
                    .param(delivery.getId())
                    .update();
            status(200).write(out);
        });
        Counted before = counted();

        runner.run(data.claim(delivery.getId()));

        assertThat(counted().minus(before)).isEqualTo(new Counted(0, 0, 0, 1));
    }

    // The wait

    @Test
    void waitIsPlacedWithinTheJitterByTheRoll() {
        AttemptRunner shortest =
                new AttemptRunner(deliveries, sender, recorder, metrics, clock, () -> 0.0);
        stub.answer(status(500));
        Delivery delivery = delivery();

        shortest.run(data.claim(delivery.getId()));

        assertThat(waitOf(delivery))
                .as("10 seconds less the jitter of 0.2")
                .isEqualTo(Duration.ofSeconds(8));
    }

    @Test
    void runnerOfTheApplicationPlacesEveryWaitWithinTheJitterByChance() {
        policy("{\"schedule\": [\"100s\"], \"jitter\": 0.1}");
        Set<Duration> waits = new HashSet<>();

        for (int i = 0; i < 6; i++) {
            stub.answer(status(500));
            Delivery delivery = delivery();
            applicationRunner().run(data.claim(delivery.getId()));
            waits.add(waitOf(delivery));
        }

        assertThat(waits)
                .allSatisfy(wait ->
                        assertThat(wait).isBetween(Duration.ofSeconds(90), Duration.ofSeconds(110)))
                .as("retries that failed together do not all come back at the same moment")
                .hasSizeGreaterThan(1);
    }

    @Test
    void waitsOfTheScheduleFollowOneAnother() {
        policy("{\"schedule\": [\"5s\", \"70s\"], \"jitter\": 0}");
        stub.answer(status(500), status(500));
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));
        assertThat(waitOf(delivery)).hasSeconds(5);

        makeDue(delivery);
        runner.run(data.claim(delivery.getId()));
        assertThat(waitOf(delivery)).hasSeconds(70);
    }

    @Test
    void policyThatCannotBeUsedGivesWayToTheDefaultOne(CapturedOutput output) {
        jdbc.sql("UPDATE connections SET retry_policy = '{\"maxAttempts\": \"many\"}' WHERE id = ?")
                .param(connection.getId())
                .update();
        stub.answer(status(500));
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));

        assertThat(find(delivery).getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(waitOf(delivery)).hasSeconds(10);
        assertThat(output.getOut())
                .contains(
                        "Connection "
                                + connection.getId()
                                + " has a retry policy that cannot be used, so the default one"
                                + " applies: \"maxAttempts\" must be a whole number");
    }

    /**
     * Once the event is loaded, the lines of the attempt have its source too, here that of the
     * policy that cannot be used. The worker puts the other ids, and it is not here.
     */
    @Test
    void linesOfAnAttemptHaveItsSource() {
        jdbc.sql("UPDATE connections SET retry_policy = '{\"maxAttempts\": \"many\"}' WHERE id = ?")
                .param(connection.getId())
                .update();
        stub.answer(status(500));
        Delivery delivery = delivery();
        // The thread of the test can have the ids of a test before it that asked a service
        // directly, as no request does: a bulk retry puts its destination.
        MDC.clear();

        try (LogLines lines = LogLines.open()) {
            runner.run(data.claim(delivery.getId()));

            assertThat(lines.contextOf("has a retry policy that cannot be used"))
                    .isEqualTo(Map.of(LogContext.SOURCE_ID, source.getId().toString()));
        } finally {
            MDC.clear();
        }
    }

    // A claim that is no longer held

    @Test
    void nothingIsSentWhenTheClaimHasRunOutAndTheDeliveryIsInTheQueueAgain(CapturedOutput output) {
        Delivery delivery = delivery();
        Delivery claimed = data.claim(delivery.getId());
        jdbc.sql(
                        """
                        UPDATE deliveries
                        SET state = 'RETRYING', locked_until = NULL, next_attempt_at = now()
                        WHERE id = ?
                        """)
                .param(delivery.getId())
                .update();
        Map<String, Object> before = data.deliveryRow(delivery.getId());

        runner.run(claimed);

        assertThat(stub.connections()).isZero();
        assertThat(data.deliveryRow(delivery.getId())).isEqualTo(before);
        assertThat(attempts.findByDeliveryId(delivery.getId())).isEmpty();
        assertThat(output.getOut())
                .contains(
                        "Delivery "
                                + delivery.getId()
                                + " is not sent, because the claim for attempt 1 is no longer"
                                + " held");
    }

    @Test
    void nothingIsSentForAClaimThatAnotherClaimHasFollowed() {
        Delivery delivery = delivery();
        Delivery first = data.claim(delivery.getId());
        jdbc.sql("UPDATE deliveries SET state = 'RETRYING', next_attempt_at = now() WHERE id = ?")
                .param(delivery.getId())
                .update();
        Delivery second = data.claim(delivery.getId());
        assertThat(second.getAttemptCount()).isEqualTo(2);

        runner.run(first);

        assertThat(stub.connections()).as("the first claim is not the one that counts").isZero();

        runner.run(second);

        assertThat(stub.request().header("Postfly-Attempt")).isEqualTo("2");
        assertThat(find(delivery).getState()).isEqualTo(DeliveryState.SUCCEEDED);
    }

    @Test
    void nothingIsSentForADeliveryThatIsGone() {
        Delivery delivery = delivery();
        Delivery claimed = data.claim(delivery.getId());
        jdbc.sql("DELETE FROM deliveries WHERE id = ?").param(delivery.getId()).update();

        runner.run(claimed);

        assertThat(stub.connections()).isZero();
    }

    @Test
    void attemptThatEndsAfterItsClaimRanOutIsKeptButDoesNotChangeTheDelivery(
            CapturedOutput output) {
        Delivery delivery = delivery();
        stub.answer(out -> {
            // While the request is under way, the claim runs out and the delivery is put
            // back in the queue.
            jdbc.sql(
                            """
                            UPDATE deliveries
                            SET state = 'RETRYING', locked_until = NULL,
                                next_attempt_at = now() + interval '1 hour'
                            WHERE id = ?
                            """)
                    .param(delivery.getId())
                    .update();
            status(200).write(out);
        });

        runner.run(data.claim(delivery.getId()));

        Delivery after = find(delivery);
        assertThat(after.getState()).isEqualTo(DeliveryState.RETRYING);
        assertThat(after.getLastStatus()).isNull();
        assertThat(attempts.findByDeliveryId(delivery.getId()))
                .extracting(DeliveryAttempt::getStatusCode)
                .containsExactly(200);
        assertThat(output.getOut())
                .contains(
                        "Attempt 1 of delivery "
                                + delivery.getId()
                                + " ended after its claim had run out");
    }

    @Test
    void attemptsThatEndWhileTheirClaimIsHeldSayNothingAboutALostClaim(CapturedOutput output) {
        stub.answer(answer(500, "down for a moment"), status(204));
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));
        makeDue(delivery);
        runner.run(data.claim(delivery.getId()));

        assertThat(find(delivery).getState()).isEqualTo(DeliveryState.SUCCEEDED);
        assertThat(output.getAll())
                .as("neither the attempt that is tried again nor the one that delivers")
                .doesNotContain("ended after its claim had run out")
                .doesNotContain("is no longer held");
    }

    // After an attempt that was cut off

    @Test
    void attemptAfterOneThatWasCutOffIsMadeAndRecordedUnderTheNextNumber() {
        stub.answer(status(200));
        Delivery delivery = delivery();
        data.claim(delivery.getId());
        data.letTheClaimRunOut(delivery.getId());
        assertThat(deliveries.putBackAbandoned()).isEqualTo(1);
        assertThat(find(delivery).getLastError()).isEqualTo(DeliveryRepository.ATTEMPT_CUT_OFF);

        runner.run(data.claim(delivery.getId()));

        Delivery after = find(delivery);
        assertThat(after.getState()).isEqualTo(DeliveryState.SUCCEEDED);
        assertThat(after.getAttemptCount()).isEqualTo(2);
        assertThat(after.getLastError()).isNull();
        assertThat(stub.request().header("Postfly-Attempt")).isEqualTo("2");
        assertThat(attempts.findByDeliveryId(delivery.getId()))
                .extracting(DeliveryAttempt::getAttemptNumber)
                .containsExactly(2);
    }

    /** A delivery does not fail by an attempt that was cut off. It ends with a real result. */
    @Test
    void oneMoreAttemptIsMadeWhenTheLastOneThatThePolicyAllowsWasCutOff() {
        policy("{\"maxAttempts\": 1}");
        stub.answer(status(503));
        Delivery delivery = delivery();
        data.claim(delivery.getId());
        data.letTheClaimRunOut(delivery.getId());
        deliveries.putBackAbandoned();
        assertThat(find(delivery).getState()).isEqualTo(DeliveryState.RETRYING);

        runner.run(data.claim(delivery.getId()));

        Delivery after = find(delivery);
        assertThat(after.getState()).as("and it is the last one").isEqualTo(DeliveryState.FAILED);
        assertThat(after.getAttemptCount()).isEqualTo(2);
        assertThat(after.getLastStatus()).isEqualTo(503);
        assertThat(stub.requests()).hasSize(1);
    }

    // Outside a transaction

    @Test
    void noDatabaseConnectionIsHeldWhileTheRequestIsUnderWay() {
        AtomicInteger heldDuringTheRequest = new AtomicInteger(-1);
        stub.answer(out -> {
            heldDuringTheRequest.set(connectionsInUse());
            status(200).write(out);
        });
        Delivery delivery = delivery();
        Delivery claimed = data.claim(delivery.getId());
        assertThat(connectionsInUse()).as("before the attempt").isZero();

        runner.run(claimed);

        assertThat(heldDuringTheRequest).hasValue(0);
        assertThat(find(delivery).getState()).isEqualTo(DeliveryState.SUCCEEDED);
    }

    @Test
    void headersAndSigningSecretOfTheDestinationAreUsed() {
        destination.setHeaders(cipher.encrypt("{\"Authorization\": \"Bearer t0ken\"}"));
        destination.setSigningSecret(cipher.encrypt("s3cret"));
        destinations.saveAndFlush(destination);
        Delivery delivery = delivery();

        runner.run(data.claim(delivery.getId()));

        assertThat(stub.request().header("Authorization")).isEqualTo("Bearer t0ken");
        assertThat(stub.request().header("Postfly-Signature")).matches("t=\\d+,v1=[0-9a-f]{64}");
    }

    /** A pending delivery of a new event through the connection, due now. */
    private Delivery delivery() {
        return data.delivery(data.event(source), connection);
    }

    private Delivery find(Delivery delivery) {
        return deliveries.findById(delivery.getId()).orElseThrow();
    }

    private void policy(String json) {
        connection.setRetryPolicy(data.json(json));
        connection = connections.saveAndFlush(connection);
    }

    private AttemptRunner applicationRunner() {
        return new AttemptRunner(deliveries, sender, recorder, metrics, clock);
    }

    private Counted counted() {
        return new Counted(
                entered("retrying"),
                entered("succeeded"),
                entered("failed"),
                meters.get("postfly.delivery.duration").timer().count());
    }

    private double entered(String state) {
        return meters.get("postfly.deliveries").tag("state", state).counter().count();
    }

    /** What the metrics counted: the deliveries that entered three states, and the attempts. */
    private record Counted(double retrying, double succeeded, double failed, double timed) {

        Counted minus(Counted other) {
            return new Counted(
                    retrying - other.retrying,
                    succeeded - other.succeeded,
                    failed - other.failed,
                    timed - other.timed);
        }
    }

    private void makeDue(Delivery delivery) {
        jdbc.sql("UPDATE deliveries SET next_attempt_at = now() WHERE id = ?")
                .param(delivery.getId())
                .update();
    }

    /**
     * How long the delivery waits for its next attempt, from the moment the last one was stored.
     * Both times are set by one statement, so the difference is exact.
     */
    private Duration waitOf(Delivery delivery) {
        long millis =
                jdbc.sql(
                                """
                                SELECT round(
                                    extract(epoch FROM next_attempt_at - updated_at) * 1000)
                                FROM deliveries WHERE id = ?
                                """)
                        .param(delivery.getId())
                        .query(Long.class)
                        .single();
        return Duration.ofMillis(millis);
    }

    private int connectionsInUse() {
        return ((HikariDataSource) dataSource).getHikariPoolMXBean().getActiveConnections();
    }
}
