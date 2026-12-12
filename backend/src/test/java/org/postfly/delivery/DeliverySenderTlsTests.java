package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postfly.IntegrationTest;
import org.postfly.StubDestination;
import org.postfly.TestCertificate;
import org.postfly.TestData;
import org.postfly.common.Header;
import org.postfly.connections.Connection;
import org.postfly.crypto.SecretCipher;
import org.postfly.delivery.AttemptResult.Failure;
import org.postfly.delivery.AttemptResult.Response;
import org.postfly.destinations.Destination;
import org.postfly.destinations.guard.DestinationGuard;
import org.postfly.destinations.guard.TestGuards;
import org.postfly.events.Event;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sending to a destination that speaks HTTPS. The destination is a stub on this machine with a
 * certificate that the test makes for the name {@code hooks.example.test}.
 *
 * <p>Postfly trusts the certificate authorities that Java trusts. A test makes Java trust the
 * stub's certificate in the way an operator would, with the system properties for the trust store.
 */
@IntegrationTest
@Transactional
class DeliverySenderTlsTests {

    private static final String NAME_IN_THE_CERTIFICATE = "hooks.example.test";
    private static final byte[] BODY = "{\"type\": \"test\"}".getBytes(StandardCharsets.UTF_8);

    private static Path certificate;

    @Autowired private SecretCipher cipher;

    @Autowired private Clock clock;

    @Autowired private TestData data;

    private StubDestination stub;
    private final List<AutoCloseable> toClose = new ArrayList<>();

    @BeforeAll
    static void makeCertificate(@TempDir Path directory) {
        certificate = TestCertificate.create(directory, NAME_IN_THE_CERTIFICATE);
    }

    @BeforeEach
    void startStub() {
        stub = opened(new StubDestination(TestCertificate.serverContext(certificate)));
    }

    @AfterEach
    void closeWhatTheTestOpened() throws Exception {
        for (AutoCloseable closeable : toClose) {
            closeable.close();
        }
    }

    @Test
    void requestArrivesWhenJavaTrustsTheCertificateAndItIsForTheHostOfTheUrl() {
        DeliverySender trusting = senderThatTrusts(certificate);

        AttemptResult result =
                send(trusting, "https://" + NAME_IN_THE_CERTIFICATE + ":" + stub.port() + "/hooks");

        assertThat(result).isInstanceOf(Response.class);
        assertThat(((Response) result).status()).isEqualTo(200);
        assertThat(stub.request().body()).isEqualTo(BODY);
        assertThat(stub.request().header("Host"))
                .isEqualTo(NAME_IN_THE_CERTIFICATE + ":" + stub.port());
        assertThat(stub.request().header("Postfly-Attempt")).isEqualTo("1");
    }

    @Test
    void certificateForAnotherNameIsNotAccepted() {
        DeliverySender trusting = senderThatTrusts(certificate);

        AttemptResult result =
                send(trusting, "https://other.example.test:" + stub.port() + "/hooks");

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).error())
                .startsWith("The secure connection (TLS) could not be set up: ")
                .contains("other.example.test");
        assertThat(((Failure) result).retryable()).isTrue();
        assertThat(stub.requests()).as("nothing was sent").isEmpty();
    }

    /** The name is checked, and not the address that the connection goes to. */
    @Test
    void certificateIsNotAcceptedForTheAddressAlone() {
        DeliverySender trusting = senderThatTrusts(certificate);

        AttemptResult result = send(trusting, "https://127.0.0.1:" + stub.port() + "/hooks");

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).error())
                .startsWith("The secure connection (TLS) could not be set up: ");
        assertThat(stub.requests()).as("nothing was sent").isEmpty();
    }

    @Test
    void certificateThatJavaDoesNotTrustIsNotAccepted() {
        DeliverySender ordinary = opened(new DeliverySender(toThisMachine(), cipher, clock));

        AttemptResult result =
                send(ordinary, "https://" + NAME_IN_THE_CERTIFICATE + ":" + stub.port() + "/hooks");

        assertThat(result).isInstanceOf(Failure.class);
        assertThat(((Failure) result).error())
                .startsWith("The secure connection (TLS) could not be set up: ");
        assertThat(((Failure) result).retryable()).isTrue();
        assertThat(stub.requests()).as("nothing was sent").isEmpty();
    }

    private AttemptResult send(DeliverySender sender, String url) {
        Source source = data.source("s-" + UUID.randomUUID());
        Destination destination = data.destination(url);
        Connection connection = data.connection(source, destination);
        Event event =
                data.event(
                        source,
                        "POST",
                        List.of(new Header("Content-Type", "application/json")),
                        BODY);
        Delivery claimed = data.claim(data.delivery(event, connection).getId());
        return sender.send(claimed, event, destination);
    }

    /**
     * A sender that is made while Java's settings name the file as the trust store. It keeps what
     * it read then, so the settings can go back to what they were at once.
     */
    private DeliverySender senderThatTrusts(Path trustStore) {
        Map<String, String> settings =
                Map.of(
                        "javax.net.ssl.trustStore",
                        trustStore.toString(),
                        "javax.net.ssl.trustStorePassword",
                        TestCertificate.PASSWORD,
                        "javax.net.ssl.trustStoreType",
                        "PKCS12");
        Map<String, String> before = new HashMap<>();
        settings.forEach((name, value) -> before.put(name, System.setProperty(name, value)));
        try {
            return opened(new DeliverySender(toThisMachine(), cipher, clock));
        } finally {
            before.forEach((name, value) -> {
                if (value == null) {
                    System.clearProperty(name);
                } else {
                    System.setProperty(name, value);
                }
            });
        }
    }

    /** A guard for which every host name is this machine. */
    private static DestinationGuard toThisMachine() {
        return TestGuards.guard(true, host -> List.of(InetAddress.getByName("127.0.0.1")));
    }

    private <T extends AutoCloseable> T opened(T closeable) {
        toClose.add(closeable);
        return closeable;
    }
}
