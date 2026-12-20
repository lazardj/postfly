package org.postfly.ingest;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.postfly.logging.LogContext;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * The inbound URL of every source: {@code POST}, {@code PUT} or {@code PATCH} to {@code
 * /in/{slug}}.
 *
 * <ul>
 *   <li>{@code 200} with {@code {"id": "..."}} and a {@code Postfly-Event-Id} header: the webhook
 *       is stored. A webhook the source had already stored gets the id of the first event and a
 *       {@code Postfly-Duplicate: true} header.
 *   <li>{@code 401}: the signature is missing or wrong. Nothing is stored.
 *   <li>{@code 404}: no enabled source has this slug.
 *   <li>{@code 413}: the body is larger than {@code POSTFLY_INGEST_MAX_BODY_BYTES}.
 * </ul>
 */
@RestController
class IngestController {

    static final String EVENT_ID_HEADER = "Postfly-Event-Id";
    static final String DUPLICATE_HEADER = "Postfly-Duplicate";

    private final IngestService ingest;
    private final int maxBodyBytes;

    IngestController(
            IngestService ingest, @Value("${postfly.ingest.max-body-bytes}") int maxBodyBytes) {
        if (maxBodyBytes < 1) {
            throw new IllegalArgumentException(
                    "POSTFLY_INGEST_MAX_BODY_BYTES must be at least 1, but it is " + maxBodyBytes);
        }
        this.ingest = ingest;
        this.maxBodyBytes = maxBodyBytes;
    }

    @RequestMapping(
            path = "/in/{slug}",
            method = {RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH})
    ResponseEntity<Map<String, Object>> receive(
            @PathVariable String slug, HttpServletRequest request) throws IOException {
        Optional<Source> source = ingest.findSource(slug);
        if (source.isEmpty()) {
            return error(
                    HttpStatus.NOT_FOUND,
                    "source_not_found",
                    "No source receives webhooks at this URL.");
        }
        LogContext.source(source.get().getId());
        byte[] body = RequestCapture.readBody(request, maxBodyBytes);
        if (body == null) {
            ingest.refuseTooLarge(source.get(), maxBodyBytes);
            return error(
                    HttpStatus.CONTENT_TOO_LARGE,
                    "body_too_large",
                    "The request body is larger than " + maxBodyBytes + " bytes.");
        }
        return switch (ingest.ingest(source.get(), RequestCapture.capture(request, body))) {
            case IngestResult.Accepted accepted -> stored(accepted.eventId(), false);
            case IngestResult.Duplicate duplicate -> stored(duplicate.eventId(), true);
            // The reason stays in the log. The sender only learns that the check failed.
            case IngestResult.Rejected rejected ->
                    error(
                            HttpStatus.UNAUTHORIZED,
                            "signature_invalid",
                            "The signature of the request could not be verified.");
        };
    }

    private static ResponseEntity<Map<String, Object>> stored(UUID eventId, boolean duplicate) {
        ResponseEntity.BodyBuilder response =
                ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(EVENT_ID_HEADER, eventId.toString());
        if (duplicate) {
            response.header(DUPLICATE_HEADER, "true");
        }
        return response.body(Map.of("id", eventId.toString()));
    }

    private static ResponseEntity<Map<String, Object>> error(
            HttpStatus status, String code, String message) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", Map.of("code", code, "message", message)));
    }
}
