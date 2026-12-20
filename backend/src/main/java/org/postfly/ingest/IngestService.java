package org.postfly.ingest;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter.MeterProvider;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Optional;
import java.util.UUID;
import org.postfly.connections.filter.FilterSubject;
import org.postfly.crypto.SecretCipher;
import org.postfly.events.EventRepository;
import org.postfly.events.NewEvent;
import org.postfly.logging.LogContext;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.postfly.sources.SourceSlug;
import org.postfly.sources.verify.SignatureVerifier;
import org.postfly.sources.verify.VerificationResult;
import org.postfly.sources.verify.VerifierRegistry;
import org.postfly.sources.verify.WebhookRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Takes in a webhook: finds the source, checks the signature and stores the event.
 *
 * <p>This is the path every webhook goes through, so it stays small. It makes no network calls and
 * parses nothing beyond what verification and deduplication need.
 */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);

    private final SourceRepository sources;
    private final VerifierRegistry verifiers;
    private final SecretCipher cipher;
    private final EventRepository events;
    private final EventRouter router;
    private final TransactionTemplate transaction;
    private final MeterProvider<Counter> received;

    IngestService(
            SourceRepository sources,
            VerifierRegistry verifiers,
            SecretCipher cipher,
            EventRepository events,
            EventRouter router,
            TransactionTemplate transaction,
            MeterRegistry meters) {
        this.sources = sources;
        this.verifiers = verifiers;
        this.cipher = cipher;
        this.events = events;
        this.router = router;
        this.transaction = transaction;
        this.received =
                Counter.builder("postfly.events.received")
                        .description("Webhooks received, by source and by what became of them")
                        .withRegistry(meters);
    }

    /**
     * The enabled source with this slug. Callers look the source up first, so a request for an
     * unknown source can be refused before its body is read.
     *
     * @param slug the last part of the inbound URL
     */
    public Optional<Source> findSource(String slug) {
        if (!SourceSlug.isValid(slug)) {
            return Optional.empty();
        }
        return sources.findBySlug(slug).filter(Source::isEnabled);
    }

    /**
     * @throws org.postfly.crypto.DecryptionException if the source's secret cannot be decrypted.
     *     Nothing is stored then.
     */
    public IngestResult ingest(Source source, ReceivedRequest request) {
        WebhookRequest webhook = new WebhookRequest(request.headers(), request.body());

        Optional<SignatureVerifier> verifier = verifiers.find(source.getVerifier());
        if (verifier.isEmpty()) {
            return reject(source, "The source uses an unknown verifier: " + source.getVerifier());
        }
        VerificationResult verification =
                verifier.get().verify(webhook, secretOf(source), source.getVerifierConfig());
        if (!verification.accepted()) {
            return reject(source, verification.reason());
        }

        NewEvent event =
                new NewEvent(
                        source.getId(),
                        DedupeKeys.compute(source, verifier.get(), webhook),
                        request.method(),
                        request.path(),
                        request.query(),
                        request.headers(),
                        request.body(),
                        request.contentType(),
                        verification.isVerified());
        FilterSubject subject = new FilterSubject(request.headers(), request.body());
        IngestResult result = transaction.execute(status -> store(event, subject));
        count(source, result instanceof IngestResult.Accepted ? "accepted" : "duplicate");
        return result;
    }

    /**
     * Runs in one transaction: the event is stored together with its deliveries, or not at all. An
     * event without its deliveries would never be sent, and the sender, told that it was received,
     * would not send it again.
     */
    private IngestResult store(NewEvent event, FilterSubject subject) {
        // A second try covers the rare case that the first event with this key was deleted
        // between the insert that found it and the lookup of its id.
        for (int attempt = 0; attempt < 2; attempt++) {
            Optional<UUID> stored = events.insertUnlessDuplicate(event);
            if (stored.isPresent()) {
                LogContext.event(stored.get());
                router.route(stored.get(), event.sourceId(), subject);
                return new IngestResult.Accepted(stored.get());
            }
            Optional<UUID> original = events.findIdByDedupeKey(event.sourceId(), event.dedupeKey());
            if (original.isPresent()) {
                return new IngestResult.Duplicate(original.get());
            }
        }
        throw new IllegalStateException("The event could be neither stored nor found");
    }

    /**
     * Notes a webhook whose body is larger than Postfly takes, which is not stored. It counts as
     * rejected.
     */
    public void refuseTooLarge(Source source, int maxBodyBytes) {
        reject(source, "The body is larger than " + maxBodyBytes + " bytes.");
    }

    private IngestResult reject(Source source, String reason) {
        // The reason comes from the verifier and the source's settings, never from the request.
        // By its id: the slug is the address that the webhooks of the source are sent to.
        log.info("A webhook was rejected (source id {}): {}", source.getId(), reason);
        count(source, "rejected");
        return new IngestResult.Rejected(reason);
    }

    private byte[] secretOf(Source source) {
        return source.getSecret() == null ? null : cipher.decrypt(source.getSecret());
    }

    /** By the id of the source, as the log names it: never by its slug. */
    private void count(Source source, String result) {
        received.withTags("source", source.getId().toString(), "result", result).increment();
    }
}
