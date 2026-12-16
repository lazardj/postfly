package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.postfly.StubDestination.answer;
import static org.postfly.StubDestination.hangUp;
import static org.postfly.StubDestination.never;
import static org.postfly.StubDestination.pause;
import static org.postfly.StubDestination.raw;
import static org.postfly.StubDestination.status;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.StubDestination;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.connections.Connection;
import org.postfly.crypto.EncryptedValue;
import org.postfly.crypto.SecretCipher;
import org.postfly.delivery.AttemptResult.Failure;
import org.postfly.delivery.AttemptResult.Response;
import org.postfly.destinations.Destination;
import org.postfly.destinations.TestResult;
import org.postfly.destinations.guard.DestinationGuard;
import org.postfly.destinations.guard.HostResolver;
import org.postfly.destinations.guard.TestGuards;
import org.postfly.events.Event;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.annotation.Transactional;

/** One attempt to deliver: what the destination gets, and what Postfly makes of its answer. */
@IntegrationTest
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class DeliverySenderTests {

    private static final byte[] BODY = "{\"type\": \"test\"}".getBytes(StandardCharsets.UTF_8);
    private static final Header JSON = new Header("Content-Type", "application/json");

    /** Longer than anything here takes that does not wait for a timeout of 10 seconds. */
    private static final Duration SOON = Duration.ofSeconds(5);

    /** The application's sender. It may send to this machine, as the settings of the tests say. */
    @Autowired private DeliverySender sender;

    @Autowired private DestinationGuard guard;

    @Autowired private SecretCipher cipher;

    @Autowired private Clock clock;

    @Autowired private DeliveryRepository deliveries;

    @Autowired private TestData data;

    private final StubDestination stub = new StubDestination();
    private Source source;
    private final List<AutoCloseable> toClose = new ArrayList<>(List.of(stub));

    @AfterEach
    void closeWhatTheTestOpened() throws Exception {
        for (AutoCloseable closeable : toClose) {
            closeable.close();
        }
    }

    // What the destination gets

    @Test
    void bodyArrivesByteForByte() {
        byte[] body = new byte[700];
        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) i;
        }
        Event event = event("POST", body, new Header("Content-Type", "application/octet-stream"));

        AttemptResult result = send(event, destination(stub.url("/hooks")));

        assertThat(result).isInstanceOf(Response.class);
        assertThat(stub.request().body()).isEqualTo(body);
        assertThat(stub.request().header("Content-Length")).isEqualTo("700");
        assertThat(stub.request().header("Content-Type")).isEqualTo("application/octet-stream");
    }

    @Test
    void emptyBodyIsSentWithALengthOfZero() {
        send(event("POST", new byte[0]), destination(stub.url("/hooks")));

        assertThat(stub.request().body()).isEmpty();
        assertThat(stub.request().header("Content-Length")).isEqualTo("0");
        assertThat(stub.request().header("Content-Type")).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT", "PATCH"})
    void requestHasTheMethodOfTheEvent(String method) {
        send(event(method, BODY, JSON), destination(stub.url("/hooks")));

        assertThat(stub.request().method()).isEqualTo(method);
    }

    @Test
    void requestGoesToTheUrlOfTheDestinationAsItIsWritten() {
        Event event = event("POST", BODY, JSON);
        assertThat(event.getPath()).startsWith("/in/");
        assertThat(event.getQuery()).isEqualTo("from=source");

        send(event, destination(stub.url("/hooks/billing%20eu?token=a%2Fb&x=1#part")));

        assertThat(stub.request().target()).isEqualTo("/hooks/billing%20eu?token=a%2Fb&x=1");
        assertThat(stub.request().header("Host")).isEqualTo("127.0.0.1:" + stub.port());
    }

    @Test
    void urlWithoutAPathAsksForTheRoot() {
        send(event("POST", BODY, JSON), destination("http://127.0.0.1:" + stub.port()));

        assertThat(stub.request().target()).isEqualTo("/");
    }

    @Test
    void headersOfTheEventArePassedOnAsTheyCame() {
        Event event =
                event(
                        "POST",
                        BODY,
                        new Header("X-GitHub-Event", "push"),
                        new Header("content-TYPE", "application/json"),
                        new Header("X-Twice", "one"),
                        new Header("X-Bytes", "café ÿ \u0080\u009f"),
                        new Header("X-Twice", "two"),
                        new Header("Authorization", "Bearer from-the-source"));

        send(event, destination(stub.url("/hooks")));

        assertThat(stub.request().headers())
                .startsWith(
                        new Header("X-GitHub-Event", "push"),
                        new Header("content-TYPE", "application/json"),
                        new Header("X-Twice", "one"),
                        new Header("X-Bytes", "café ÿ \u0080\u009f"),
                        new Header("X-Twice", "two"),
                        new Header("Authorization", "Bearer from-the-source"));
    }

    @Test
    void headersOfTheSourcesConnectionAreNotPassedOn() {
        Event event =
                event(
                        "POST",
                        BODY,
                        JSON,
                        new Header("Host", "postfly.example.test"),
                        new Header("Content-Length", "999"),
                        new Header("Connection", "keep-alive, X-Hop"),
                        new Header("X-Hop", "1"),
                        new Header("Keep-Alive", "timeout=5"),
                        new Header("Transfer-Encoding", "chunked"),
                        new Header("Accept-Encoding", "gzip"),
                        new Header("Expect", "100-continue"),
                        new Header("Cookie", "session=of-the-source"),
                        new Header("X-Kept", "yes"));

        AttemptResult result = send(event, destination(stub.url("/hooks")));

        assertThat(result).isInstanceOf(Response.class);
        assertThat(stub.request().names())
                .containsExactlyInAnyOrder(
                        "Content-Type",
                        "X-Kept",
                        "Postfly-Event-Id",
                        "Postfly-Delivery-Id",
                        "Postfly-Attempt",
                        "Idempotency-Key",
                        "Connection",
                        "Host",
                        "Content-Length",
                        "User-Agent");
        assertThat(stub.request().header("Host")).isEqualTo("127.0.0.1:" + stub.port());
        assertThat(stub.request().header("Content-Length")).isEqualTo("16");
        assertThat(stub.request().body()).isEqualTo(BODY);
    }

    @Test
    void postflysHeadersSayWhichDeliveryAndWhichAttemptItIs() {
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination(stub.url("/hooks")));

        sender.send(attempt.claimed(), event, attempt.destination());

        StubDestination.Request request = stub.request();
        assertThat(request.header("Postfly-Event-Id")).isEqualTo(event.getId().toString());
        assertThat(request.header("Postfly-Delivery-Id"))
                .isEqualTo(attempt.claimed().getId().toString());
        assertThat(request.header("Postfly-Attempt")).isEqualTo("1");
        assertThat(request.header("Idempotency-Key"))
                .isEqualTo(event.getId() + ":" + attempt.connection().getId());
    }

    @Test
    void laterAttemptHasTheSameIdempotencyKeyAndBody() {
        Event event = event("POST", BODY, JSON);
        Attempt first = attempt(event, destination(stub.url("/hooks")));
        stub.answer(status(500), status(200));

        sender.send(first.claimed(), event, first.destination());
        deliveries.retryLater(first.claimed().getId(), 1, 500, null, Duration.ZERO);
        Delivery again = data.claim(first.claimed().getId());
        sender.send(again, event, first.destination());

        StubDestination.Request one = stub.requests().get(0);
        StubDestination.Request two = stub.requests().get(1);
        assertThat(one.header("Postfly-Attempt")).isEqualTo("1");
        assertThat(two.header("Postfly-Attempt")).isEqualTo("2");
        assertThat(two.header("Idempotency-Key"))
                .isEqualTo(one.header("Idempotency-Key"))
                .isEqualTo(event.getId() + ":" + first.connection().getId());
        assertThat(two.header("Postfly-Delivery-Id")).isEqualTo(one.header("Postfly-Delivery-Id"));
        assertThat(two.body()).isEqualTo(one.body()).isEqualTo(BODY);
    }

    @Test
    void whatTheSourceSentUnderPostflysNamesIsReplaced() {
        Event event =
                event(
                        "POST",
                        BODY,
                        JSON,
                        new Header("postfly-attempt", "99"),
                        new Header("Idempotency-Key", "of-the-source"),
                        new Header("Postfly-Signature", "t=1,v1=forged"));

        send(event, destination(stub.url("/hooks")));

        assertThat(stub.request().header("Postfly-Attempt")).isEqualTo("1");
        assertThat(stub.request().header("Idempotency-Key")).startsWith(event.getId() + ":");
        assertThat(stub.request().header("Postfly-Signature")).isNull();
    }

    @Test
    void headersOfTheDestinationAreAdded() {
        Destination destination = destination(stub.url("/hooks"));
        destination.setHeaders(
                cipher.encrypt(
                        "{\"Authorization\": \"Bearer tok_s3cret\", \"X-Team\": \"Grüße\"}"));
        Event event =
                event("POST", BODY, JSON, new Header("authorization", "Bearer from-the-source"));

        send(event, destination);

        assertThat(stub.request().header("Authorization")).isEqualTo("Bearer tok_s3cret");
        assertThat(stub.request().header("X-Team").getBytes(StandardCharsets.ISO_8859_1))
                .as("sent as UTF-8")
                .isEqualTo("Grüße".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void requestIsSignedWithTheSecretOfTheDestination() {
        DeliverySender at1700000000 =
                opened(
                        new DeliverySender(
                                guard,
                                cipher,
                                Clock.fixed(Instant.ofEpochSecond(1_700_000_000), ZoneOffset.UTC)));
        Destination destination = destination(stub.url("/hooks"));
        destination.setSigningSecret(cipher.encrypt("s3cret"));
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        // printf '1700000000.{"type": "test"}' | openssl dgst -sha256 -hmac 's3cret'
        String expected =
                "t=1700000000,v1=c66208fca7fcb1ff7c605499eaadd0f661865918ab0e7c40af8f9cc3b659e5d5";

        at1700000000.send(attempt.claimed(), event, destination);

        assertThat(stub.request().header("Postfly-Signature")).isEqualTo(expected);
    }

    @Test
    void signatureHasTheTimeOfTheAttempt() {
        Destination destination = destination(stub.url("/hooks"));
        destination.setSigningSecret(cipher.encrypt("s3cret"));
        long before = clock.instant().getEpochSecond();

        send(event("POST", BODY, JSON), destination);

        String signature = stub.request().header("Postfly-Signature");
        assertThat(signature).matches("t=\\d+,v1=[0-9a-f]{64}");
        long signed = Long.parseLong(signature.substring(2, signature.indexOf(',')));
        assertThat(signed).isBetween(before, clock.instant().getEpochSecond());
    }

    @Test
    void requestToADestinationWithoutASecretIsNotSigned() {
        send(event("POST", BODY, JSON), destination(stub.url("/hooks")));

        assertThat(stub.request().header("Postfly-Signature")).isNull();
    }

    @Test
    void userAgentOfTheSourceIsPassedOn() {
        send(
                event("POST", BODY, JSON, new Header("User-Agent", "GitHub-Hookshot/abc")),
                destination(stub.url("/hooks")));

        assertThat(stub.request().header("User-Agent")).isEqualTo("GitHub-Hookshot/abc");
    }

    @Test
    void requestNamesPostflyWhenTheSourceNamedNoUserAgent() {
        send(event("POST", BODY, JSON), destination(stub.url("/hooks")));

        assertThat(stub.request().header("User-Agent")).isEqualTo("Postfly");
    }

    @Test
    void everyAttemptOpensAConnectionOfItsOwnAndSaysSo() {
        Destination destination = destination(stub.url("/hooks"));

        send(event("POST", BODY, JSON), destination);
        send(event("POST", BODY, JSON), destination);

        assertThat(stub.connections()).isEqualTo(2);
        assertThat(stub.requests()).hasSize(2);
        assertThat(stub.requests().get(0).header("Connection")).isEqualTo("close");
        assertThat(stub.requests().get(1).header("Connection")).isEqualTo("close");
    }

    /** More than an HTTP client allows to one host at a time when nobody tells it otherwise. */
    @Test
    void manyAttemptsToOneDestinationRunAtTheSameTime() throws Exception {
        int attempts = 40;
        CountDownLatch allHaveArrived = new CountDownLatch(attempts);
        for (int i = 0; i < attempts; i++) {
            stub.answer(out -> {
                allHaveArrived.countDown();
                if (allHaveArrived.await(3, TimeUnit.SECONDS)) {
                    status(200).write(out);
                }
            });
        }
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination(stub.url("/hooks")));

        List<Future<AttemptResult>> results = new ArrayList<>();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < attempts; i++) {
                results.add(
                        threads.submit(() ->
                                sender.send(attempt.claimed(), event, attempt.destination())));
            }
        }

        for (Future<AttemptResult> result : results) {
            assertThat(result.get()).isInstanceOf(Response.class);
        }
        assertThat(stub.requests()).hasSize(attempts);
    }

    @Test
    void cookieOfAnAnswerIsNotSentWithTheNextRequest() {
        Destination destination = destination(stub.url("/hooks"));
        stub.answer(answer(200, "", new Header("Set-Cookie", "session=abc; Path=/")));

        send(event("POST", BODY, JSON), destination);
        send(event("POST", BODY, JSON), destination);

        assertThat(stub.requests().get(1).header("Cookie")).isNull();
    }

    // What Postfly makes of the answer

    @Test
    void answerComesBackWithItsStatusHeadersAndBody() {
        stub.answer(
                answer(
                        202,
                        "{\"accepted\": true}",
                        new Header("content-type", "application/json"),
                        new Header("X-Twice", "one"),
                        new Header("Retry-After", "120"),
                        new Header("X-Twice", "two"),
                        new Header("X-Bytes", "café")));

        AttemptResult result = send(event("POST", BODY, JSON), destination(stub.url("/hooks")));

        assertThat(result).isInstanceOf(Response.class);
        Response response = (Response) result;
        assertThat(response.status()).isEqualTo(202);
        assertThat(response.headers())
                .containsExactly(
                        new Header("content-type", "application/json"),
                        new Header("X-Twice", "one"),
                        new Header("Retry-After", "120"),
                        new Header("X-Twice", "two"),
                        new Header("X-Bytes", "café"),
                        new Header("Content-Length", "18"));
        assertThat(response.bodySnippet()).isEqualTo("{\"accepted\": true}");
        assertThat(response.durationMs()).isBetween(0, 5_000);
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 201, 204, 400, 401, 404, 408, 429, 500, 502, 503})
    void everyStatusIsAnAnswerAndTheRequestIsSentOnce(int status) {
        stub.answer(
                answer(status, "", new Header("Retry-After", "1")),
                answer(299, "a second request was sent"));

        AttemptResult result = send(event("PUT", BODY, JSON), destination(stub.url("/hooks")));

        assertThat(result).isInstanceOf(Response.class);
        assertThat(((Response) result).status()).isEqualTo(status);
        assertThat(((Response) result).bodySnippet()).isNull();
        assertThat(stub.requests()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 303, 307, 308})
    void redirectIsAnAnswerAndIsNotFollowed(int status) {
        StubDestination elsewhere = opened(new StubDestination());
        stub.answer(answer(status, "moved", new Header("Location", elsewhere.url("/moved"))));

        AttemptResult result = send(event("POST", BODY, JSON), destination(stub.url("/hooks")));

        assertThat(result).isInstanceOf(Response.class);
        assertThat(((Response) result).status()).isEqualTo(status);
        assertThat(((Response) result).headers())
                .contains(new Header("Location", elsewhere.url("/moved")));
        assertThat(elsewhere.connections()).isZero();
        assertThat(stub.requests()).hasSize(1);
    }

    @Test
    void onlyTheStartOfALongBodyIsKept() {
        String body = "0123456789".repeat(500);
        stub.answer(answer(200, body));

        AttemptResult result = send(event("POST", BODY, JSON), destination(stub.url("/hooks")));

        assertThat(((Response) result).bodySnippet()).isEqualTo(body.substring(0, 2048));
    }

    @Test
    void bodyThatIsExactlyAsLongAsTheSnippetIsKeptWhole() {
        String body = "0123456789".repeat(205).substring(0, 2048);
        stub.answer(answer(200, body));

        AttemptResult result = send(event("POST", BODY, JSON), destination(stub.url("/hooks")));

        assertThat(((Response) result).bodySnippet()).isEqualTo(body);
    }

    @Test
    void longBodyIsNotReadToItsEnd() {
        stub.answer(out -> {
            raw("HTTP/1.1 200 OK\r\nContent-Length: 1000000\r\n\r\n" + "x".repeat(4096)).write(out);
            out.flush();
            pause(StubDestination.LONG);
        });

        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination(stub.url("/hooks")));

        long start = System.nanoTime();
        AttemptResult result = sender.send(attempt.claimed(), event, attempt.destination());
        Duration taken = Duration.ofNanos(System.nanoTime() - start);

        assertThat(((Response) result).bodySnippet()).isEqualTo("x".repeat(2048));
        assertThat(taken).as("far less than the timeout of 10 seconds").isLessThan(SOON);
    }

    @Test
    void bodyIsReadAsUtf8UnlessTheAnswerNamesACharset() {
        byte[] latin = {'c', 'a', 'f', (byte) 0xe9};
        stub.answer(
                answer(200, "Grüße", new Header("Content-Type", "text/plain")),
                answer(200, latin, new Header("Content-Type", "text/plain; charset=ISO-8859-1")),
                answer(200, latin, new Header("Content-Type", "text/plain; charset=no-such")),
                answer(200, latin, new Header("Content-Type", "text/plain; charset=?!")),
                answer(200, latin));
        Destination destination = destination(stub.url("/hooks"));

        assertThat(snippet(send(event("POST", BODY, JSON), destination))).isEqualTo("Grüße");
        assertThat(snippet(send(event("POST", BODY, JSON), destination))).isEqualTo("café");
        assertThat(snippet(send(event("POST", BODY, JSON), destination))).isEqualTo("caf�");
        assertThat(snippet(send(event("POST", BODY, JSON), destination))).isEqualTo("caf�");
        assertThat(snippet(send(event("POST", BODY, JSON), destination))).isEqualTo("caf�");
    }

    @Test
    void answerCountsOnceItsStatusAndHeadersHaveArrived() {
        stub.answer(out -> {
            raw("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nthe first part").write(out);
            out.flush();
            pause(StubDestination.LONG);
        });
        Destination destination = destination(stub.url("/hooks"));
        destination.setTimeoutMs(400);

        AttemptResult result = send(event("POST", BODY, JSON), destination);

        assertThat(result).isInstanceOf(Response.class);
        assertThat(((Response) result).status()).isEqualTo(200);
        assertThat(((Response) result).bodySnippet()).isEqualTo("the first part");
        assertThat(((Response) result).durationMs()).isBetween(400, 5_000);
    }

    @Test
    void answerWhoseBodyBreaksOffStillCounts() {
        stub.answer(raw("HTTP/1.1 500 Oops\r\nContent-Length: 100\r\n\r\nthe first part"));

        AttemptResult result = send(event("POST", BODY, JSON), destination(stub.url("/hooks")));

        assertThat(((Response) result).status()).isEqualTo(500);
        assertThat(((Response) result).bodySnippet()).isEqualTo("the first part");
    }

    // An attempt without an answer

    @Test
    void attemptEndsAtTheTimeoutWhenNoAnswerComes() {
        stub.answer(never());
        Destination destination = destination(stub.url("/hooks"));
        destination.setTimeoutMs(400);

        AttemptResult result = send(event("POST", BODY, JSON), destination);

        assertThat(result).isInstanceOf(Failure.class);
        Failure failure = (Failure) result;
        assertThat(failure.error()).isEqualTo("The destination did not answer within 400 ms.");
        assertThat(failure.retryable()).isTrue();
        assertThat(failure.durationMs()).isBetween(400, 5_000);
        assertThat(stub.requests()).as("the request had been sent").hasSize(1);
    }

    /** No single step takes long here, so only a limit on the whole attempt ends it. */
    @Test
    void answerThatKeepsComingInSmallPartsEndsAtTheTimeout() {
        stub.answer(out -> {
            raw("HTTP/1.1 200 OK\r\n").write(out);
            for (int i = 0; i < 100; i++) {
                raw("X-Slow: 1\r\n").write(out);
                out.flush();
                pause(Duration.ofMillis(50));
            }
        });
        Destination destination = destination(stub.url("/hooks"));
        destination.setTimeoutMs(400);

        AttemptResult result = send(event("POST", BODY, JSON), destination);

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).error())
                .isEqualTo("The destination did not answer within 400 ms.");
        assertThat(((Failure) result).durationMs()).isBetween(400, 5_000);
    }

    @Test
    void attemptThatIsStuckSettingUpTlsEndsAtTheTimeout() {
        // The stub does not speak TLS. It waits for a request that never comes.
        Destination destination = destination("https://127.0.0.1:" + stub.port() + "/hooks");
        destination.setTimeoutMs(400);

        AttemptResult result = send(event("POST", BODY, JSON), destination);

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).error())
                .isEqualTo("The destination did not answer within 400 ms.");
        assertThat(((Failure) result).retryable()).isTrue();
        assertThat(((Failure) result).durationMs()).isBetween(400, 5_000);
    }

    /**
     * 192.0.2.1 is reserved for documentation, so nothing answers there. On most networks the
     * connection is then left waiting, and the timeout has to end it. On a network that says at
     * once that there is no way to the address, the attempt fails sooner, which is fine too.
     */
    @Test
    void attemptThatCannotConnectEndsByTheTimeout() {
        DeliverySender toNowhere =
                senderThatResolves(true, host -> List.of(InetAddress.getByName("192.0.2.1")));
        Destination destination = destination("http://nowhere.example.test:81/hooks");
        destination.setTimeoutMs(400);
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult result = toNowhere.send(attempt.claimed(), event, destination);

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).retryable()).isTrue();
        assertThat(((Failure) result).durationMs()).isBetween(0, 5_000);
    }

    /** A lookup cannot be cut short. What matters is that nothing is sent once it is too late. */
    @Test
    void lookupThatComesBackAfterTheTimeoutEndsTheAttemptBeforeAnythingIsSent() {
        DeliverySender slow =
                senderThatResolves(
                        true,
                        host -> {
                            try {
                                pause(Duration.ofMillis(900));
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                            return List.of(InetAddress.getByName("127.0.0.1"));
                        });
        Destination destination =
                destination("http://hooks.example.test:" + stub.port() + "/hooks");
        destination.setTimeoutMs(300);
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult result = slow.send(attempt.claimed(), event, destination);

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).error())
                .isEqualTo("The destination did not answer within 300 ms.");
        assertThat(((Failure) result).retryable()).isTrue();
        assertThat(((Failure) result).durationMs()).isBetween(900, 5_000);
        assertThat(stub.connections()).isZero();
    }

    /**
     * The HTTP client answers a stop that comes at an unexpected moment with an error of its own
     * kind, which is no fault of Postfly's.
     */
    @Test
    void errorOfAnotherKindAfterTheTimeoutIsATimeoutToo(CapturedOutput output) {
        DeliverySender odd =
                senderThatResolves(
                        true,
                        host -> {
                            try {
                                pause(Duration.ofMillis(600));
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                            throw new IllegalStateException("stopped at an odd moment");
                        });
        Destination destination = destination("http://hooks.example.test/hooks");
        destination.setTimeoutMs(300);
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult result = odd.send(attempt.claimed(), event, destination);

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).error())
                .isEqualTo("The destination did not answer within 300 ms.");
        assertThat(((Failure) result).retryable()).isTrue();
        assertThat(((Failure) result).durationMs()).isBetween(600, 5_000);
        assertThat(output.getAll()).doesNotContain("stopped at an odd moment");
    }

    @Test
    void refusedConnectionCanBeTriedAgain() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = socket.getLocalPort();
        }

        AttemptResult result =
                send(
                        event("POST", BODY, JSON),
                        destination("http://127.0.0.1:" + closedPort + "/hooks?token=s3cret"));

        assertThat(result).isInstanceOf(Failure.class);
        Failure failure = (Failure) result;
        assertThat(failure.error())
                .startsWith("The request failed: Connect to http://127.0.0.1:" + closedPort)
                .contains("Connection refused")
                .doesNotContain("s3cret");
        assertThat(failure.retryable()).isTrue();
        assertThat(failure.durationMs()).isBetween(0, 5_000);
    }

    @Test
    void connectionThatIsClosedWithoutAnAnswerCanBeTriedAgain() {
        stub.answer(hangUp(), answer(299, "a second request was sent"));

        AttemptResult result = send(event("PUT", BODY, JSON), destination(stub.url("/hooks")));

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).error()).startsWith("The request failed: ");
        assertThat(((Failure) result).retryable()).isTrue();
        assertThat(((Failure) result).durationMs()).isNotNull();
        assertThat(stub.requests()).as("Postfly's client does not try again by itself").hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "this is not HTTP\r\n\r\n",
                "HTTP/1.1 two hundred OK\r\n\r\n",
                "HTTP/1.1 200 OK\r\nno colon in this line\r\n\r\n"
            })
    void answerThatIsNotHttpCanBeTriedAgain(String answer) {
        stub.answer(raw(answer));

        AttemptResult result = send(event("POST", BODY, JSON), destination(stub.url("/hooks")));

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).error()).startsWith("The request failed: ");
        assertThat(((Failure) result).retryable()).isTrue();
    }

    @Test
    void answerMayHaveManyHeadersButNotWithoutEnd() {
        stub.answer(
                raw(
                        "HTTP/1.1 200 OK\r\n"
                                + "X-Many: 1\r\n".repeat(199)
                                + "Content-Length: 0\r\n\r\n"),
                raw(
                        "HTTP/1.1 200 OK\r\n"
                                + "X-Many: 1\r\n".repeat(200)
                                + "Content-Length: 0\r\n\r\n"));
        Destination destination = destination(stub.url("/hooks"));

        AttemptResult allowed = send(event("POST", BODY, JSON), destination);
        AttemptResult tooMany = send(event("POST", BODY, JSON), destination);

        assertThat(allowed).isInstanceOf(Response.class);
        assertThat(((Response) allowed).headers()).hasSize(200);
        assertThat(tooMany).isInstanceOf(Failure.class);
        assertThat(((Failure) tooMany).retryable()).isTrue();
    }

    @Test
    void headerOfAnAnswerMayBeLongButNotWithoutEnd() {
        String longest = "X-Long: " + "x".repeat(16 * 1024 - "X-Long: ".length());
        stub.answer(
                raw("HTTP/1.1 200 OK\r\n" + longest + "\r\nContent-Length: 0\r\n\r\n"),
                raw("HTTP/1.1 200 OK\r\n" + longest + "x\r\nContent-Length: 0\r\n\r\n"));
        Destination destination = destination(stub.url("/hooks"));

        AttemptResult allowed = send(event("POST", BODY, JSON), destination);
        AttemptResult tooLong = send(event("POST", BODY, JSON), destination);

        assertThat(allowed).isInstanceOf(Response.class);
        assertThat(tooLong).isInstanceOf(Failure.class);
        assertThat(((Failure) tooLong).retryable()).isTrue();
    }

    @Test
    void destinationThatDoesNotSpeakTlsCanBeTriedAgain() {
        stub.answerAnythingWith(raw("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n"));

        AttemptResult result =
                send(
                        event("POST", BODY, JSON),
                        destination("https://127.0.0.1:" + stub.port() + "/hooks"));

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).error())
                .startsWith("The secure connection (TLS) could not be set up: ");
        assertThat(((Failure) result).retryable()).isTrue();
        assertThat(stub.requests()).isEmpty();
    }

    // Where Postfly may send

    @Test
    void metadataAddressIsNeverSentTo() {
        AttemptResult result =
                send(
                        event("POST", BODY, JSON),
                        destination("http://169.254.169.254/latest/meta-data/"));

        assertThat(result)
                .isEqualTo(
                        new Failure(
                                "169.254.169.254 is a link-local address. Postfly never sends to"
                                        + " such addresses.",
                                false,
                                null));
    }

    @Test
    void nameOfTheMetadataAddressIsNeverSentTo() {
        DeliverySender open =
                senderThatResolves(true, host -> List.of(InetAddress.getByName("169.254.169.254")));
        Destination destination = destination("http://metadata.example.test/latest/");
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult result = open.send(attempt.claimed(), event, destination);

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).error())
                .startsWith("metadata.example.test resolves to 169.254.169.254");
        assertThat(((Failure) result).retryable()).isFalse();
        assertThat(((Failure) result).durationMs()).isNull();
    }

    @Test
    void privateAddressIsNotSentToWhenTheSettingsSaySo() {
        DeliverySender publicOnly = senderThatResolves(false, HostResolver.system());
        Destination destination = destination(stub.url("/hooks"));
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult result = publicOnly.send(attempt.claimed(), event, destination);

        assertThat(result)
                .isEqualTo(
                        new Failure(
                                "127.0.0.1 is a loopback address, and"
                                        + " POSTFLY_DESTINATIONS_ALLOW_PRIVATE is false.",
                                false,
                                null));
        assertThat(stub.connections()).isZero();
    }

    @Test
    void nameWithAPrivateAddressIsNotSentToWhenTheSettingsSaySo() {
        DeliverySender publicOnly =
                senderThatResolves(false, host -> List.of(InetAddress.getByName("127.0.0.1")));
        Destination destination =
                destination("http://hooks.example.test:" + stub.port() + "/hooks");
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult result = publicOnly.send(attempt.claimed(), event, destination);

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).retryable()).isFalse();
        assertThat(stub.connections()).isZero();
    }

    @Test
    void requestGoesToTheAddressThatWasChecked() {
        List<String> lookups = new ArrayList<>();
        DeliverySender withNames =
                senderThatResolves(
                        true,
                        host -> {
                            lookups.add(host);
                            // The first answer is the stub. A second lookup would get an address
                            // where nothing listens, as a name does that is made to change.
                            return List.of(
                                    InetAddress.getByName(
                                            lookups.size() == 1 ? "127.0.0.1" : "127.0.0.2"));
                        });
        Destination destination =
                destination("http://hooks.example.test:" + stub.port() + "/hooks");
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult result = withNames.send(attempt.claimed(), event, destination);

        assertThat(result).isInstanceOf(Response.class);
        assertThat(lookups).as("one lookup for the check and the connection").hasSize(1);
        assertThat(stub.request().header("Host")).isEqualTo("hooks.example.test:" + stub.port());
    }

    @Test
    void everyAttemptIsCheckedAgain() {
        List<String> lookups = new ArrayList<>();
        DeliverySender withNames =
                senderThatResolves(
                        true,
                        host -> {
                            lookups.add(host);
                            // The name moves to the metadata address after the first attempt.
                            return List.of(
                                    InetAddress.getByName(
                                            lookups.size() == 1 ? "127.0.0.1" : "169.254.169.254"));
                        });
        Destination destination =
                destination("http://hooks.example.test:" + stub.port() + "/hooks");
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult first = withNames.send(attempt.claimed(), event, destination);
        AttemptResult second = withNames.send(attempt.claimed(), event, destination);

        assertThat(first).isInstanceOf(Response.class);
        assertThat(second).isInstanceOf(Failure.class);
        assertThat(((Failure) second).retryable()).isFalse();
        assertThat(stub.requests()).hasSize(1);
    }

    @Test
    void hostNameWithAnUnderscoreIsSentTo() {
        DeliverySender withNames =
                senderThatResolves(true, host -> List.of(InetAddress.getByName("127.0.0.1")));
        Destination destination = destination("http://billing_api:" + stub.port() + "/hooks");
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult result = withNames.send(attempt.claimed(), event, destination);

        assertThat(result).isInstanceOf(Response.class);
        assertThat(stub.request().header("Host")).isEqualTo("billing_api:" + stub.port());
    }

    @ParameterizedTest
    @ValueSource(strings = {"xn--bcher-kva.example.test", "b\u00fccher.example.test"})
    void hostNameWithLettersBeyondAsciiIsCheckedAndSentInItsAsciiForm(String host) {
        List<String> lookups = new ArrayList<>();
        DeliverySender withNames =
                senderThatResolves(
                        true,
                        name -> {
                            lookups.add(name);
                            return List.of(InetAddress.getByName("127.0.0.1"));
                        });
        Destination destination = destination("http://" + host + ":" + stub.port() + "/hooks");
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult result = withNames.send(attempt.claimed(), event, destination);

        assertThat(result).isInstanceOf(Response.class);
        assertThat(lookups).containsExactly("xn--bcher-kva.example.test");
        assertThat(stub.request().header("Host"))
                .isEqualTo("xn--bcher-kva.example.test:" + stub.port());
    }

    @Test
    void hostNameWithoutAnAddressCanBeTriedAgain() {
        DeliverySender withNames =
                senderThatResolves(
                        true,
                        host -> {
                            throw new UnknownHostException(host);
                        });
        Destination destination = destination("http://gone.example.test/hooks");
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult result = withNames.send(attempt.claimed(), event, destination);

        assertThat(result)
                .isEqualTo(
                        new Failure(
                                "The host name gone.example.test could not be resolved.",
                                true,
                                null));
    }

    // Settings of a destination that cannot be used

    @ParameterizedTest
    @ValueSource(
            strings = {
                "not a url",
                "http://127.0.0.1 /hooks",
                "http://127.0.0.1/ho oks",
                "http://[::1/hooks",
                "http://::1/hooks",
                "http://127.0.0.1:port/hooks",
                "http://127.0.0.1:65536/hooks",
                "http://127.0.0.1:99999999999/hooks",
                "http://127.0.0.1:-1/hooks",
                "http://127.0.0.1:+80/hooks",
                "http://127.0.0.1:80:90/hooks",
                "https://"
            })
    void urlThatIsNoUrlStopsTheAttempt(String url) {
        assertThat(send(event("POST", BODY, JSON), destination(url)))
                .isEqualTo(new Failure("The destination's URL is not a valid URL.", false, null));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ftp://127.0.0.1/hooks",
                "file:///etc/passwd",
                "mailto:someone@example.test",
                "//127.0.0.1/hooks",
                "127.0.0.1/hooks",
                "/hooks"
            })
    void urlThatIsNotHttpStopsTheAttempt(String url) {
        assertThat(send(event("POST", BODY, JSON), destination(url)))
                .isEqualTo(
                        new Failure(
                                "The destination's URL must start with http:// or https://.",
                                false,
                                null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http:///hooks", "http:hooks", "http://:8080/hooks", "http://?a=b"})
    void urlWithoutAHostStopsTheAttempt(String url) {
        assertThat(send(event("POST", BODY, JSON), destination(url)))
                .isEqualTo(new Failure("The destination's URL has no host.", false, null));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://user:s3cret@127.0.0.1/hooks",
                "http://user@127.0.0.1/hooks",
                "https://:s3cret@127.0.0.1/hooks",
                "http://a@b@127.0.0.1/hooks"
            })
    void urlWithANameOrAPasswordStopsTheAttempt(String url) {
        AttemptResult result = send(event("POST", BODY, JSON), destination(url));

        assertThat(result)
                .isEqualTo(
                        new Failure(
                                "The destination's URL has a user name or a password in it. Put"
                                        + " them in the destination's headers instead.",
                                false,
                                null));
    }

    @Test
    void schemeOfTheUrlCanBeInCapitals() {
        AttemptResult result =
                send(
                        event("POST", BODY, JSON),
                        destination("HTTP://127.0.0.1:" + stub.port() + "/hooks"));

        assertThat(result).isInstanceOf(Response.class);
        assertThat(stub.requests()).hasSize(1);
    }

    @Test
    void headersThatCannotBeUsedStopTheAttempt() {
        Destination destination = destination(stub.url("/hooks"));
        destination.setHeaders(cipher.encrypt("{\"Host\": \"elsewhere.example.test\"}"));

        AttemptResult result = send(event("POST", BODY, JSON), destination);

        assertThat(result)
                .isEqualTo(
                        new Failure(
                                "The destination's header Host cannot be set. Postfly decides it"
                                        + " for every request.",
                                false,
                                null));
        assertThat(stub.connections()).isZero();
    }

    @Test
    void emptySigningSecretStopsTheAttempt() {
        Destination destination = destination(stub.url("/hooks"));
        destination.setSigningSecret(cipher.encrypt(""));

        AttemptResult result = send(event("POST", BODY, JSON), destination);

        assertThat(result)
                .isEqualTo(new Failure("The destination's signing secret is empty.", false, null));
        assertThat(stub.connections()).isZero();
    }

    @Test
    void headersThatCannotBeDecryptedStopTheAttemptForNow() {
        Destination destination = destination(stub.url("/hooks"));
        destination.setHeaders(changed(cipher.encrypt("{\"Authorization\": \"Bearer s3cret\"}")));

        AttemptResult result = send(event("POST", BODY, JSON), destination);

        assertThat(result)
                .isEqualTo(
                        new Failure(
                                "The destination's headers or its signing secret cannot be used."
                                        + " The encrypted value could not be decrypted. Either it"
                                        + " was changed, or it was encrypted with a different"
                                        + " POSTFLY_ENCRYPTION_KEY.",
                                true,
                                null));
        assertThat(stub.connections()).isZero();
    }

    @Test
    void secretThatCannotBeDecryptedStopsTheAttemptForNow() {
        Destination destination = destination(stub.url("/hooks"));
        destination.setSigningSecret(changed(cipher.encrypt("s3cret")));

        AttemptResult result = send(event("POST", BODY, JSON), destination);

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).error())
                .startsWith("The destination's headers or its signing secret cannot be used.");
        assertThat(((Failure) result).retryable()).isTrue();
        assertThat(((Failure) result).durationMs()).isNull();
        assertThat(stub.connections()).as("not sent without the signature").isZero();
    }

    // What the settings of a destination ask

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://127.0.0.1/hooks",
                "https://billing.example.test/hooks?a=b&c=d",
                "HTTP://127.0.0.1:8080",
                "http://[::1]:8080/hooks",
                "http://billing_service:3000/hooks",
                "https://bücher.example.test/"
            })
    void urlThatARequestCanBeMadeForHasNoProblem(String url) {
        assertThat(sender.problemWithUrl(url)).isEmpty();
    }

    /** The settings and the attempt go by the same rules, in the same words. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://exa mple.test/",
                "http://127.0.0.1:port/hooks",
                "https://",
                "ftp://127.0.0.1/hooks",
                "127.0.0.1/hooks",
                "/hooks",
                "http:///hooks",
                "http://:8080/hooks",
                "http://user:s3cret@127.0.0.1/hooks",
                "http://user@127.0.0.1/hooks"
            })
    void problemWithAUrlIsWhatStopsAnAttemptToIt(String url) {
        AttemptResult attempt = send(event("POST", BODY, JSON), destination(url));

        assertThat(attempt).isInstanceOf(Failure.class);
        assertThat(sender.problemWithUrl(url)).contains(((Failure) attempt).error());
        assertThat(sender.problemWithUrl(url).orElseThrow()).doesNotContain("s3cret");
    }

    /** That is decided when a request is sent, by the addresses that the host has then. */
    @Test
    void urlToAnAddressThatPostflyNeverSendsToIsNoProblemOfTheUrl() {
        assertThat(sender.problemWithUrl("http://169.254.169.254/latest/meta-data/")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{\"Authorization\": \"Bearer t\"}",
                "{\"Cookie\": \"a=b\", \"X-Name\": \"café €\", \"User-Agent\": \"Mine/1\"}"
            })
    void headersThatCanBeSentHaveNoProblem(String headers) {
        assertThat(sender.problemWithHeaders(headers.getBytes(StandardCharsets.UTF_8))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "[]",
                "not json",
                "{\"X A\": \"1\"}",
                "{\"Host\": \"elsewhere.example.test\"}",
                "{\"Postfly-Test\": \"true\"}",
                "{\"X-A\": 5}",
                "{\"X-A\": \"one\\ntwo s3cret\"}"
            })
    void problemWithHeadersIsWhatStopsAnAttemptWithThem(String headers) {
        Destination destination = destination(stub.url("/hooks"));
        destination.setHeaders(cipher.encrypt(headers));

        AttemptResult attempt = send(event("POST", BODY, JSON), destination);

        assertThat(attempt).isInstanceOf(Failure.class);
        assertThat(sender.problemWithHeaders(headers.getBytes(StandardCharsets.UTF_8)))
                .contains(((Failure) attempt).error());
        assertThat(((Failure) attempt).error()).doesNotContain("s3cret");
        assertThat(stub.connections()).isZero();
    }

    // A test request

    @Test
    void testRequestCarriesNoEventAndSaysThatItIsATest() {
        Destination destination = destination(stub.url("/hooks?team=a"));
        destination.setHeaders(cipher.encrypt("{\"Authorization\": \"Bearer t\"}"));
        stub.answer(answer(202, "taken"));

        TestResult result = sender.sendTest(destination);

        assertThat(result.succeeded()).isTrue();
        assertThat(result.statusCode()).isEqualTo(202);
        assertThat(result.responseSnippet()).isEqualTo("taken");
        assertThat(result.error()).isNull();
        assertThat(result.durationMs()).isBetween(0, 5_000);
        StubDestination.Request request = stub.request();
        assertThat(request.method()).isEqualTo(DeliverySender.TEST_METHOD).isEqualTo("POST");
        assertThat(request.target()).isEqualTo("/hooks?team=a");
        assertThat(new String(request.body(), StandardCharsets.UTF_8))
                .isEqualTo(DeliverySender.TEST_BODY);
        assertThat(request.names())
                .containsExactlyInAnyOrder(
                        "Content-Type",
                        "Authorization",
                        "Postfly-Test",
                        "Connection",
                        "Content-Length",
                        "Host",
                        "User-Agent");
        assertThat(request.header("Postfly-Test")).isEqualTo("true");
    }

    @Test
    void testRequestIsSignedAtTheTimeItIsSent() {
        Instant time = Instant.parse("2026-03-04T05:06:07Z");
        DeliverySender atThatTime =
                opened(new DeliverySender(guard, cipher, Clock.fixed(time, ZoneOffset.UTC)));
        Destination destination = destination(stub.url("/hooks"));
        destination.setSigningSecret(cipher.encrypt("s3cret"));

        atThatTime.sendTest(destination);

        assertThat(stub.request().header("Postfly-Signature"))
                .isEqualTo(
                        DeliverySignature.of(
                                "s3cret".getBytes(StandardCharsets.UTF_8),
                                time,
                                DeliverySender.TEST_BODY.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void testRequestSaysHowLongTheAnswerTook() {
        stub.answer(out -> {
            pause(Duration.ofMillis(250));
            status(204).write(out);
        });

        TestResult result = sender.sendTest(destination(stub.url("/hooks")));

        assertThat(result.succeeded()).isTrue();
        assertThat(result.statusCode()).isEqualTo(204);
        assertThat(result.durationMs()).isBetween(250, 5_000);
    }

    @Test
    void testRequestThatGetsNoAnswerIsAResultWithTheError() {
        stub.answer(never());
        Destination destination = destination(stub.url("/hooks"));
        destination.setTimeoutMs(300);

        TestResult result = sender.sendTest(destination);

        assertThat(result.succeeded()).isFalse();
        assertThat(result.statusCode()).isNull();
        assertThat(result.responseSnippet()).isNull();
        assertThat(result.error()).isEqualTo("The destination did not answer within 300 ms.");
        assertThat(result.durationMs()).isBetween(300, 5_000);
    }

    @Test
    void faultInPostflyDuringATestRequestIsAResultAndIsLogged(CapturedOutput output) {
        DeliverySender broken =
                senderThatResolves(
                        true,
                        host -> {
                            throw new IllegalStateException("the lookup broke");
                        });
        Destination destination = destination("http://hooks.example.test/hooks");

        TestResult result = broken.sendTest(destination);

        assertThat(result)
                .isEqualTo(
                        new TestResult(
                                false,
                                null,
                                null,
                                null,
                                "Postfly could not send the request (IllegalStateException). Its"
                                        + " log has the details."));
        assertThat(output.getAll())
                .contains(
                        "The test request to destination "
                                + destination.getId()
                                + " could not be sent")
                .contains("the lookup broke");
    }

    // Faults and logs

    @Test
    void faultInPostflyIsAResultAndIsLogged(CapturedOutput output) {
        DeliverySender broken =
                senderThatResolves(
                        true,
                        host -> {
                            throw new IllegalStateException("the lookup broke");
                        });
        Destination destination = destination("http://hooks.example.test/hooks");
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult result = broken.send(attempt.claimed(), event, destination);

        assertThat(result)
                .isEqualTo(
                        new Failure(
                                "Postfly could not send the request (IllegalStateException). Its"
                                        + " log has the details.",
                                true,
                                null));
        assertThat(output.getAll())
                .contains("Delivery " + attempt.claimed().getId() + " could not be sent")
                .contains("the lookup broke");
    }

    @Test
    void senderThatIsClosedGivesAResultToo() {
        DeliverySender closed = new DeliverySender(guard, cipher, clock);
        closed.close();
        Destination destination = destination(stub.url("/hooks"));
        Event event = event("POST", BODY, JSON);
        Attempt attempt = attempt(event, destination);

        AttemptResult result = closed.send(attempt.claimed(), event, destination);

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).retryable()).isTrue();
        assertThat(stub.connections()).isZero();
    }

    @Test
    void nothingOfARequestOrAnAnswerIsLogged(CapturedOutput output) {
        Destination destination = destination(stub.url("/hooks?token=url-s3cret"));
        destination.setHeaders(cipher.encrypt("{\"Authorization\": \"Bearer header-s3cret\"}"));
        destination.setSigningSecret(cipher.encrypt("signing-s3cret"));
        destination.setTimeoutMs(400);
        Event event =
                event(
                        "POST",
                        "{\"card\": \"body-s3cret\"}".getBytes(StandardCharsets.UTF_8),
                        JSON,
                        new Header("X-Source-Token", "source-s3cret"));
        stub.answer(
                answer(500, "answer-s3cret", new Header("X-Answer", "answer-header-s3cret")),
                hangUp(),
                never());

        AttemptResult answered = send(event, destination);
        AttemptResult closed = send(event, destination);
        AttemptResult timedOut = send(event, destination);

        assertThat(answered).isInstanceOf(Response.class);
        assertThat(closed).isInstanceOf(Failure.class);
        assertThat(timedOut).isInstanceOf(Failure.class);
        assertThat(stub.requests()).hasSize(3);
        assertThat(output.getAll()).doesNotContain("s3cret");
        assertThat(((Failure) closed).error() + ((Failure) timedOut).error())
                .doesNotContain("s3cret");
        assertThat(answered.toString()).doesNotContain("s3cret");
    }

    private record Attempt(Delivery claimed, Connection connection, Destination destination) {}

    /** Sends with the application's sender, as the first attempt of a new delivery. */
    private AttemptResult send(Event event, Destination destination) {
        return sender.send(attempt(event, destination).claimed(), event, destination);
    }

    /** A delivery of the event to the destination, claimed for its first attempt. */
    private Attempt attempt(Event event, Destination destination) {
        Connection connection = data.connection(source(), destination);
        Delivery delivery = data.delivery(event, connection);
        return new Attempt(data.claim(delivery.getId()), connection, destination);
    }

    private Event event(String method, byte[] body, Header... headers) {
        return data.event(source(), method, List.of(headers), body);
    }

    private Source source() {
        if (source == null) {
            source = data.source("s-" + UUID.randomUUID());
        }
        return source;
    }

    private Destination destination(String url) {
        return data.destination(url);
    }

    private DeliverySender senderThatResolves(boolean allowPrivate, HostResolver resolver) {
        return opened(new DeliverySender(TestGuards.guard(allowPrivate, resolver), cipher, clock));
    }

    private <T extends AutoCloseable> T opened(T closeable) {
        toClose.add(closeable);
        return closeable;
    }

    private static String snippet(AttemptResult result) {
        return ((Response) result).bodySnippet();
    }

    /**
     * The value with one bit turned over, as a value is that was damaged or made with another key.
     */
    private static EncryptedValue changed(EncryptedValue value) {
        byte[] bytes = value.bytes();
        bytes[bytes.length - 1] ^= 1;
        return new EncryptedValue(bytes);
    }
}
