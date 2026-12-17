package org.postfly.delivery;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.NameValuePair;
import org.apache.hc.core5.http.config.CharCodingConfig;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.net.URIAuthority;
import org.apache.hc.core5.util.Timeout;
import org.postfly.common.Header;
import org.postfly.crypto.DecryptionException;
import org.postfly.crypto.SecretCipher;
import org.postfly.delivery.AttemptResult.Failure;
import org.postfly.delivery.AttemptResult.Response;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationSender;
import org.postfly.destinations.TestResult;
import org.postfly.destinations.guard.DestinationGuard;
import org.postfly.events.Event;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Makes one attempt to deliver an event: sends the request to the destination and reads the answer.
 *
 * <p>The request has the method and the exact body of the event. It goes to the URL of the
 * destination as that is written, so nothing of the path or the query that the source used is added
 * to it. {@link OutboundHeaders} says which headers it carries.
 *
 * <ul>
 *   <li>Every attempt opens a connection of its own, to an address that the {@link
 *       DestinationGuard} has checked for that attempt. See {@link GuardedDnsResolver}.
 *   <li>An attempt takes no longer than the destination's timeout, from the first step to the last
 *       byte that is read. Only the lookup of a host name cannot be cut short. When it comes back
 *       too late, the attempt ends there, before a connection is opened.
 *   <li>A redirect is an answer like any other. It is not followed.
 *   <li>Once the status and the headers of an answer have arrived, the destination has answered,
 *       whatever happens to the body after that. Otherwise a destination that did what it was asked
 *       would be asked again.
 * </ul>
 *
 * <p>Neither headers nor bodies are logged, and no error text contains them.
 *
 * <p>It is also what the settings of a destination ask ({@link DestinationSender}): whether a URL
 * and headers can be sent with, by the rules that an attempt goes by, and for a test request.
 */
@Component
public class DeliverySender implements DestinationSender, AutoCloseable {

    /** What Postfly calls itself in a request whose event came without a {@code User-Agent}. */
    static final String USER_AGENT = "Postfly";

    /** The method of a test request. */
    static final String TEST_METHOD = "POST";

    /** The body of a test request, which is JSON. */
    static final String TEST_BODY =
            "{\"type\":\"postfly.test\",\"message\":\"A test request from Postfly. It carries no"
                    + " event.\"}";

    private static final Header TEST_CONTENT_TYPE = new Header("Content-Type", "application/json");

    /** An answer may have this many headers. One with more is not read. */
    static final int MAX_ANSWER_HEADERS = 200;

    /**
     * A line of an answer's head may be this long, in bytes. One with a longer line is not read.
     */
    static final int MAX_ANSWER_LINE = 16 * 1024;

    /**
     * The part of a URL between the slashes and the path, with a port that is written in digits if
     * there is one. The client itself would also take {@code :-1} and {@code :+80} for a port.
     */
    private static final Pattern AUTHORITY =
            Pattern.compile("(?:.*@)?(?:\\[[^\\]]*]|[^:]*)(?::\\d*)?");

    private static final Logger log = LoggerFactory.getLogger(DeliverySender.class);

    private final SecretCipher cipher;
    private final Clock clock;
    private final CloseableHttpClient client;

    /** Ends the attempts that have used up their time. */
    private final ScheduledThreadPoolExecutor deadlines;

    DeliverySender(DestinationGuard guard, SecretCipher cipher, Clock clock) {
        this.cipher = cipher;
        this.clock = clock;
        this.client = client(guard);
        this.deadlines =
                new ScheduledThreadPoolExecutor(
                        1,
                        Thread.ofPlatform().daemon().name("postfly-delivery-deadline").factory());
        deadlines.setRemoveOnCancelPolicy(true);
    }

    private static CloseableHttpClient client(DestinationGuard guard) {
        // One character for each byte, in both directions: a header goes out with the bytes that
        // the event stored, and the headers of an answer are kept with the bytes that came.
        CharCodingConfig bytes =
                CharCodingConfig.custom().setCharset(StandardCharsets.ISO_8859_1).build();
        // The client counts in its own way. It refuses an answer that has as many headers as
        // its limit says, and a line that is as long as its limit when the line break is counted.
        Http1Config limits =
                Http1Config.custom()
                        .setMaxHeaderCount(MAX_ANSWER_HEADERS + 1)
                        .setMaxLineLength(MAX_ANSWER_LINE + 2)
                        .build();
        // The deadline of the attempt is the only clock. The client's own timeouts count single
        // steps, each from zero, and would allow an attempt that takes many times as long.
        ConnectionConfig noTimeouts =
                ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.DISABLED)
                        .setSocketTimeout(Timeout.DISABLED)
                        .build();
        return HttpClients.custom()
                .setConnectionManager(
                        PoolingHttpClientConnectionManagerBuilder.create()
                                .setDnsResolver(new GuardedDnsResolver(guard))
                                .setConnectionFactory(
                                        ManagedHttpClientConnectionFactory.builder()
                                                .charCodingConfig(bytes)
                                                .http1Config(limits)
                                                .build())
                                .setDefaultConnectionConfig(noTimeouts)
                                // How many requests run at once is for the worker to limit.
                                .setMaxConnTotal(Integer.MAX_VALUE)
                                .setMaxConnPerRoute(Integer.MAX_VALUE)
                                .build())
                // A connection that is kept would skip the guard the next time, and it may have
                // gone stale by then, which looks like a destination that fails.
                .setConnectionReuseStrategy((request, response, context) -> false)
                .setUserAgent(USER_AGENT)
                .disableRedirectHandling()
                // Trying again is decided by the retry policy, and every try is recorded.
                .disableAutomaticRetries()
                // The answer is kept as it came, and so is the body that is sent.
                .disableContentCompression()
                // Nothing of one delivery may show up in another.
                .disableCookieManagement()
                .build();
    }

    /**
     * @param claimed the delivery as the claim returned it, which says which attempt this is
     * @param event the event of the delivery
     * @param destination the destination of the delivery
     * @return what the attempt came to. Every way an attempt can go is a result, also a fault in
     *     Postfly itself, so that the retry rules always get to decide.
     */
    public AttemptResult send(Delivery claimed, Event event, Destination destination) {
        List<Header> ofPostfly = new ArrayList<>();
        ofPostfly.add(new Header(OutboundHeaders.EVENT_ID, event.getId().toString()));
        ofPostfly.add(new Header(OutboundHeaders.DELIVERY_ID, claimed.getId().toString()));
        ofPostfly.add(
                new Header(OutboundHeaders.ATTEMPT, Integer.toString(claimed.getAttemptCount())));
        ofPostfly.add(
                new Header(
                        OutboundHeaders.IDEMPOTENCY_KEY,
                        event.getId() + ":" + claimed.getConnection().getId()));
        return send(
                "Delivery " + claimed.getId(),
                event.getMethod(),
                event.getHeaders(),
                event.getBody(),
                destination,
                ofPostfly);
    }

    /**
     * Sends a request that carries no event: {@value #TEST_METHOD}, with {@link #TEST_BODY} as its
     * body and the header {@code Postfly-Test: true}. Everything else is as in a delivery: the
     * destination's own headers, the signature if the destination has a signing secret, its
     * timeout, and the guard. The headers that say which event and which delivery a request is are
     * left out, because there is none.
     */
    @Override
    public TestResult sendTest(Destination destination) {
        AttemptResult result =
                send(
                        "The test request to destination " + destination.getId(),
                        TEST_METHOD,
                        List.of(TEST_CONTENT_TYPE),
                        TEST_BODY.getBytes(StandardCharsets.UTF_8),
                        destination,
                        List.of(new Header(OutboundHeaders.TEST, OutboundHeaders.TEST_VALUE)));
        return switch (result) {
            case Response response ->
                    new TestResult(
                            RetryRules.is2xx(response.status()),
                            response.status(),
                            response.durationMs(),
                            response.bodySnippet(),
                            null);
            case Failure failure ->
                    new TestResult(false, null, failure.durationMs(), null, failure.error());
        };
    }

    @Override
    public Optional<String> problemWithUrl(String url) {
        try {
            url(url);
            return Optional.empty();
        } catch (UnusableDestinationException e) {
            return Optional.of(e.getMessage());
        }
    }

    @Override
    public Optional<String> problemWithHeaders(byte[] json) {
        try {
            OutboundHeaders.ofDestination(json);
            return Optional.empty();
        } catch (UnusableDestinationException e) {
            return Optional.of(e.getMessage());
        }
    }

    /**
     * @param what the request, as the log calls it when Postfly itself fails to send it
     * @param received the headers to pass on
     * @param ofPostfly the headers that say what the request is
     */
    private AttemptResult send(
            String what,
            String method,
            List<Header> received,
            byte[] body,
            Destination destination,
            List<Header> ofPostfly) {
        try {
            HttpUriRequestBase request = request(method, received, body, destination, ofPostfly);
            return exchange(request, destination.getTimeoutMs());
        } catch (UnusableDestinationException e) {
            return new Failure(e.getMessage(), false, null);
        } catch (DecryptionException e) {
            // Trying again helps once Postfly runs with the right key again.
            return new Failure(
                    "The destination's headers or its signing secret cannot be used. "
                            + e.getMessage(),
                    true,
                    null);
        } catch (RuntimeException e) {
            log.error("{} could not be sent, by a fault in Postfly", what, e);
            return new Failure(
                    "Postfly could not send the request ("
                            + e.getClass().getSimpleName()
                            + "). Its log has the details.",
                    true,
                    null);
        }
    }

    private HttpUriRequestBase request(
            String method,
            List<Header> received,
            byte[] body,
            Destination destination,
            List<Header> ofWhatItIs)
            throws UnusableDestinationException {
        URI url = url(destination.getUrl());
        List<Header> ofDestination =
                destination.getHeaders() == null
                        ? List.of()
                        : OutboundHeaders.ofDestination(cipher.decrypt(destination.getHeaders()));
        List<Header> ofPostfly = new ArrayList<>(ofWhatItIs);
        if (destination.getSigningSecret() != null) {
            byte[] secret = cipher.decrypt(destination.getSigningSecret());
            if (secret.length == 0) {
                throw new UnusableDestinationException(
                        "The destination's signing secret is empty.");
            }
            ofPostfly.add(
                    new Header(
                            OutboundHeaders.SIGNATURE,
                            DeliverySignature.of(secret, clock.instant(), body)));
        }

        HttpUriRequestBase request = new HttpUriRequestBase(method, url);
        for (Header header : OutboundHeaders.build(received, ofDestination, ofPostfly)) {
            request.addHeader(header.name(), header.value());
        }
        request.addHeader("Connection", "close");
        // Also for an empty body, so that the request says that its body has a length of zero.
        // The entity names no content type: the event's Content-Type header is among the headers.
        request.setEntity(new ByteArrayEntity(body, null));
        return request;
    }

    private static URI url(String text) throws UnusableDestinationException {
        URI url;
        URIAuthority authority;
        try {
            url = new URI(text);
            // Read from the raw text, because URI itself gives no host for a name with an
            // underscore, and such names are common between containers.
            String raw = url.getRawAuthority();
            if (raw != null && !AUTHORITY.matcher(raw).matches()) {
                throw new URISyntaxException(text, "The port is not a number");
            }
            authority = raw == null ? null : URIAuthority.create(raw);
        } catch (URISyntaxException | IllegalArgumentException e) {
            // The second one is what a port gives that is no port number.
            throw new UnusableDestinationException("The destination's URL is not a valid URL.");
        }
        String scheme = url.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new UnusableDestinationException(
                    "The destination's URL must start with http:// or https://.");
        }
        if (authority == null || authority.getHostName().isBlank()) {
            throw new UnusableDestinationException("The destination's URL has no host.");
        }
        if (authority.getUserInfo() != null) {
            throw new UnusableDestinationException(
                    "The destination's URL has a user name or a password in it. Put them in the"
                            + " destination's headers instead.");
        }
        return url;
    }

    private AttemptResult exchange(HttpUriRequestBase request, int timeoutMs) {
        long start = System.nanoTime();
        AtomicBoolean timeIsUp = new AtomicBoolean();
        ScheduledFuture<?> deadline =
                deadlines.schedule(
                        () -> {
                            timeIsUp.set(true);
                            request.cancel();
                        },
                        timeoutMs,
                        TimeUnit.MILLISECONDS);
        try {
            // The lookup of the host's name runs in this thread, inside the client. It asks
            // whether the time is up before it lets the client connect.
            ClassicHttpResponse response =
                    ScopedValue.where(GuardedDnsResolver.TIME_IS_UP, timeIsUp::get)
                            .call(() -> client.executeOpen(null, request, null));
            try {
                return new Response(
                        response.getCode(),
                        headers(response),
                        ResponseSnippet.read(response.getEntity()),
                        elapsedMs(start));
            } finally {
                // First the connection, then the answer. Closing the answer alone would read its
                // body to the end, however long that is and however slowly it comes.
                request.cancel();
                closeQuietly(response);
            }
        } catch (GuardedDnsResolver.Refused e) {
            return new Failure(e.getMessage(), e.retryable(), null);
        } catch (IOException | RuntimeException e) {
            if (timeIsUp.get()) {
                // Whatever the client made of being stopped. It does not always call it an I/O
                // error.
                return new Failure(
                        "The destination did not answer within " + timeoutMs + " ms.",
                        true,
                        elapsedMs(start));
            }
            if (e instanceof IOException failed) {
                return new Failure(describe(failed), true, elapsedMs(start));
            }
            throw (RuntimeException) e;
        } finally {
            deadline.cancel(false);
        }
    }

    private static List<Header> headers(ClassicHttpResponse response) {
        List<Header> headers = new ArrayList<>();
        for (NameValuePair header : response.getHeaders()) {
            headers.add(new Header(header.getName(), header.getValue()));
        }
        return headers;
    }

    private static void closeQuietly(ClassicHttpResponse response) {
        try {
            response.close();
        } catch (IOException e) {
            // The connection is gone either way.
        }
    }

    private static String describe(IOException e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            message = e.getClass().getSimpleName();
        }
        return e instanceof SSLException
                ? "The secure connection (TLS) could not be set up: " + message
                : "The request failed: " + message;
    }

    private static int elapsedMs(long start) {
        return (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - start) / 1_000_000);
    }

    /** Ends what is still being sent. The worker waits for its attempts before this is called. */
    @PreDestroy
    @Override
    public void close() {
        deadlines.shutdownNow();
        client.close(CloseMode.IMMEDIATE);
    }
}
