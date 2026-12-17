package org.postfly.events;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.postfly.common.ApiError;
import org.postfly.common.ApiException;
import org.postfly.common.InvalidInputException;
import org.postfly.common.QueryParams;
import org.postfly.common.RedactedHeaders;
import org.postfly.common.RedactedHeaders.HeaderView;
import org.postfly.events.EventDeliveries.DeliveryCounts;
import org.postfly.events.EventDeliveries.DeliveryView;
import org.postfly.sources.SourceService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The events that Postfly received, to look at. A signed-in user and an API key can both read
 * everything here. Nothing here changes an event.
 */
@RestController
@RequestMapping("/api/events")
class EventController {

    /** The query parameters of the list. */
    static final String OF_SOURCE = "source";

    static final String WITH_STATE = "state";
    static final String FROM = "from";
    static final String TO = "to";
    static final String SEARCH = "q";
    static final String CURSOR = "cursor";
    static final String LIMIT = "limit";

    static final Set<String> PARAMETERS =
            Set.of(OF_SOURCE, WITH_STATE, FROM, TO, SEARCH, CURSOR, LIMIT);

    /** How many events a page has when the request does not say, and how many it can ask for. */
    static final int DEFAULT_LIMIT = 50;

    static final int MAX_LIMIT = 200;

    /** How long a search can be. A dedupe key is no longer, and a header value seldom is. */
    static final int MAX_SEARCH_LENGTH = 500;

    /**
     * What a browser is told about a body: nothing in it is to be loaded or run. A body is whatever
     * someone sent to a source, and it is answered from the address of the web app.
     */
    static final String BODY_CONTENT_SECURITY_POLICY = "default-src 'none'; sandbox";

    private final EventService events;
    private final EventDeliveries deliveries;
    private final RedactedHeaders redacted;
    private final SourceService sources;

    EventController(
            EventService events,
            EventDeliveries deliveries,
            RedactedHeaders redacted,
            SourceService sources) {
        this.events = events;
        this.deliveries = deliveries;
        this.redacted = redacted;
        this.sources = sources;
    }

    /**
     * An event in a list: without its headers and without its body.
     *
     * @param query the raw query string of the request, without the question mark, or {@code null}
     * @param bodySize how many bytes the body has
     * @param verified whether the source's verifier accepted the signature
     * @param dedupeKey the key that a repeated webhook is known by, or {@code null}
     * @param deliveryCounts how many deliveries the event has, by their states
     */
    record EventView(
            UUID id,
            UUID sourceId,
            String method,
            String path,
            @Nullable String query,
            @Nullable String contentType,
            int bodySize,
            boolean verified,
            @Nullable String dedupeKey,
            Instant receivedAt,
            DeliveryCounts deliveryCounts) {}

    /**
     * @param nextCursor what to send as {@code cursor} for the events that come next, or {@code
     *     null} if there are no more
     */
    record EventList(List<EventView> items, @Nullable String nextCursor) {}

    /**
     * An event with what became of it. The body is not in it: it has a URL of its own.
     *
     * @param headers the request headers in the order they were sent. Those that carry a secret are
     *     there without their values.
     * @param deliveries the deliveries with their attempts, the oldest first
     */
    record EventDetailView(
            UUID id,
            UUID sourceId,
            String method,
            String path,
            @Nullable String query,
            List<HeaderView> headers,
            @Nullable String contentType,
            int bodySize,
            boolean verified,
            @Nullable String dedupeKey,
            Instant receivedAt,
            List<DeliveryView> deliveries) {}

    /**
     * The events, the newest first, a page at a time.
     *
     * <ul>
     *   <li>{@code source}: the id of a source, for its events only
     *   <li>{@code state}: for the events that have a delivery in this state
     *   <li>{@code from}, {@code to}: for the events that were received from the first moment on
     *       and before the second
     *   <li>{@code q}: for the events with this id or dedupe key, or with a header of exactly this
     *       value
     *   <li>{@code cursor}: the {@code nextCursor} of the page before, with the other parameters as
     *       they were
     *   <li>{@code limit}: how many events a page has at most
     * </ul>
     */
    @GetMapping
    @Parameter(
            name = OF_SOURCE,
            in = ParameterIn.QUERY,
            schema = @Schema(type = "string", format = "uuid"))
    @Parameter(
            name = WITH_STATE,
            in = ParameterIn.QUERY,
            schema = @Schema(ref = EventDeliveries.STATE_SCHEMA))
    @Parameter(
            name = FROM,
            in = ParameterIn.QUERY,
            schema = @Schema(type = "string", format = "date-time"))
    @Parameter(
            name = TO,
            in = ParameterIn.QUERY,
            schema = @Schema(type = "string", format = "date-time"))
    // Without its largest length: the spaces around the text do not count, and a schema cannot
    // say that.
    @Parameter(name = SEARCH, in = ParameterIn.QUERY, schema = @Schema(type = "string"))
    @Parameter(name = CURSOR, in = ParameterIn.QUERY, schema = @Schema(type = "string"))
    @Parameter(
            name = LIMIT,
            in = ParameterIn.QUERY,
            schema =
                    @Schema(
                            type = "integer",
                            minimum = "1",
                            maximum = "" + MAX_LIMIT,
                            defaultValue = "" + DEFAULT_LIMIT))
    EventList listEvents(HttpServletRequest request) {
        QueryParams params = QueryParams.of(request, PARAMETERS);
        Integer limit = params.wholeNumber(LIMIT, 1, MAX_LIMIT);
        EventService.Page page =
                events.page(
                        new EventService.Query(
                                params.id(OF_SOURCE),
                                state(params),
                                params.time(FROM),
                                params.time(TO),
                                params.text(SEARCH, MAX_SEARCH_LENGTH),
                                cursor(params),
                                limit == null ? DEFAULT_LIMIT : limit));
        return new EventList(
                page.events().stream()
                        .map(listed -> viewOf(listed.event(), listed.deliveries()))
                        .toList(),
                page.next() == null ? null : page.next().encode());
    }

    @GetMapping("/{id}")
    EventDetailView getEvent(@PathVariable UUID id) {
        EventService.Detail detail = events.find(id).orElseThrow(EventController::noSuchEvent);
        EventSummary event = detail.event();
        return new EventDetailView(
                event.id(),
                event.sourceId(),
                event.method(),
                event.path(),
                event.query(),
                // Without the signature that the source checks, whatever its header is called.
                redacted.shown(detail.headers(), sources.signatureHeadersOf(event.sourceId())),
                event.contentType(),
                event.bodySize(),
                event.verified(),
                event.dedupeKey(),
                event.receivedAt(),
                detail.deliveries());
    }

    /**
     * The body of an event, byte for byte as it was received.
     *
     * <p>It is answered as a file to save and never as what the sender said it is. A body is
     * whatever someone sent to a source. As a page, it would run in the browser of whoever opens
     * this URL, signed in as they are.
     */
    @GetMapping("/{id}/body")
    @ApiResponse(
            responseCode = "200",
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE,
                            schema = @Schema(type = "string", format = "binary")))
    ResponseEntity<byte[]> getEventBody(@PathVariable UUID id) {
        EventBody body = events.body(id).orElseThrow(EventController::noSuchEvent);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename("event-" + id + extensionFor(body.contentType()))
                                .build()
                                .toString())
                .header("Content-Security-Policy", BODY_CONTENT_SECURITY_POLICY)
                .body(body.bytes());
    }

    /**
     * How the name of the file ends that a body is saved as, by what the request said the body is.
     * One of a few endings that this code knows, so that nothing of the request gets into the name.
     * Each of them is for a file that a computer shows as text when it is opened. XML is not among
     * them: a browser that opens an XML file can run what is in it.
     */
    static String extensionFor(String contentType) {
        if (contentType == null) {
            return ".bin";
        }
        String type = contentType.strip().toLowerCase(Locale.ROOT);
        int parameters = type.indexOf(';');
        if (parameters >= 0) {
            type = type.substring(0, parameters).strip();
        }
        if (type.equals("application/json") || type.endsWith("+json")) {
            return ".json";
        }
        if (type.equals("text/plain") || type.equals("application/x-www-form-urlencoded")) {
            return ".txt";
        }
        return ".bin";
    }

    /**
     * The state that the list is asked for, as it is written in an answer.
     *
     * @return the state, or {@code null} if the request does not ask for one
     */
    private String state(QueryParams params) {
        String state = params.raw(WITH_STATE);
        if (state != null && !deliveries.states().contains(state)) {
            throw new InvalidInputException(
                    WITH_STATE,
                    "The value of %s must be one of %s."
                            .formatted(WITH_STATE, String.join(", ", deliveries.states())));
        }
        return state;
    }

    private static EventCursor cursor(QueryParams params) {
        String cursor = params.raw(CURSOR);
        if (cursor == null) {
            return null;
        }
        return EventCursor.decode(cursor)
                .orElseThrow(() ->
                        new InvalidInputException(
                                CURSOR,
                                "The value of %s must be the nextCursor of the page before."
                                        .formatted(CURSOR)));
    }

    private static EventView viewOf(EventSummary event, DeliveryCounts counts) {
        return new EventView(
                event.id(),
                event.sourceId(),
                event.method(),
                event.path(),
                event.query(),
                event.contentType(),
                event.bodySize(),
                event.verified(),
                event.dedupeKey(),
                event.receivedAt(),
                counts);
    }

    private static ApiException noSuchEvent() {
        return new ApiException(
                HttpStatus.NOT_FOUND, ApiError.NOT_FOUND, EventService.NO_SUCH_EVENT_MESSAGE);
    }
}
