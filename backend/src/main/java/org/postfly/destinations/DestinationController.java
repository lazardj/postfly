package org.postfly.destinations;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.postfly.common.JsonFields;
import org.postfly.common.QueryParams;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * The destinations of the instance. A signed-in user and an API key can both do everything here.
 *
 * <p>No answer has the signing secret of a destination or the value of one of its headers. An
 * answer says whether there is a secret, shows its end, and names the headers.
 */
@RestController
@RequestMapping("/api/destinations")
class DestinationController {

    private final DestinationService destinations;

    DestinationController(DestinationService destinations) {
        this.destinations = destinations;
    }

    /**
     * A destination as the API shows it: without its secret and without the values of its headers.
     *
     * @param url where the requests go
     * @param headerNames the names of the headers that the destination adds to every request, or
     *     {@code null} if they cannot be read with the encryption key that Postfly runs with
     * @param signingSecretSet whether the destination has a signing secret, which makes Postfly
     *     sign the requests
     * @param signingSecretHint the last characters of the secret, to recognize it by, or {@code
     *     null}: there is no secret, or it is too short to show a part of
     * @param timeoutMs how long one attempt may take, in milliseconds
     * @param maxConcurrency how many deliveries may be under way to the destination at once
     * @param paused whether the deliveries to the destination are held back
     */
    record DestinationView(
            UUID id,
            String name,
            String url,
            @Nullable List<String> headerNames,
            boolean signingSecretSet,
            @Nullable String signingSecretHint,
            int timeoutMs,
            int maxConcurrency,
            boolean paused,
            Instant createdAt,
            Instant updatedAt) {}

    record DestinationList(List<DestinationView> items) {}

    /** Every destination, the oldest first. */
    @GetMapping
    DestinationList listDestinations(HttpServletRequest request) {
        QueryParams.takesNone(request);
        return new DestinationList(destinations.list().stream().map(this::viewOf).toList());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            content = @Content(schema = @Schema(ref = DestinationSchemas.NEW)))
    DestinationView createDestination(@RequestBody JsonNode body) {
        return viewOf(destinations.create(JsonFields.of(body, DestinationService.FIELDS)));
    }

    @GetMapping("/{id}")
    DestinationView getDestination(@PathVariable UUID id) {
        return viewOf(destinations.find(id).orElseThrow(DestinationService::noSuchDestination));
    }

    /** Changes the fields that the request names, and leaves the others as they are. */
    @PatchMapping("/{id}")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            content = @Content(schema = @Schema(ref = DestinationSchemas.CHANGE)))
    DestinationView changeDestination(@PathVariable UUID id, @RequestBody JsonNode body) {
        JsonFields fields = JsonFields.of(body, DestinationService.FIELDS);
        return viewOf(
                destinations.update(id, fields).orElseThrow(DestinationService::noSuchDestination));
    }

    /** Deletes a destination that no connection uses. */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteDestination(@PathVariable UUID id) {
        if (!destinations.delete(id)) {
            throw DestinationService.noSuchDestination();
        }
    }

    /**
     * Holds the deliveries to the destination back. Pausing a paused destination changes nothing.
     */
    @PostMapping("/{id}/pause")
    DestinationView pauseDestination(
            @PathVariable UUID id,
            @Parameter(hidden = true) @RequestBody(required = false) JsonNode body) {
        return setPaused(id, true, body);
    }

    /** Lets the deliveries to the destination go again, the ones that waited first. */
    @PostMapping("/{id}/resume")
    DestinationView resumeDestination(
            @PathVariable UUID id,
            @Parameter(hidden = true) @RequestBody(required = false) JsonNode body) {
        return setPaused(id, false, body);
    }

    /**
     * Sends one test request to the destination and answers what came of it. The answer is {@code
     * 200} whenever the test was made, whatever the destination said: that is in the answer.
     */
    @PostMapping("/{id}/test")
    TestResult testDestination(
            @PathVariable UUID id,
            @Parameter(hidden = true) @RequestBody(required = false) JsonNode body) {
        JsonFields.takesNone(body, JsonFields.NO_FIELDS_MESSAGE);
        return destinations.test(id).orElseThrow(DestinationService::noSuchDestination);
    }

    private DestinationView setPaused(UUID id, boolean paused, JsonNode body) {
        JsonFields.takesNone(body, JsonFields.NO_FIELDS_MESSAGE);
        return viewOf(
                destinations
                        .setPaused(id, paused)
                        .orElseThrow(DestinationService::noSuchDestination));
    }

    private DestinationView viewOf(Destination destination) {
        return new DestinationView(
                destination.getId(),
                destination.getName(),
                destination.getUrl(),
                destinations.headerNames(destination),
                destination.getSigningSecret() != null,
                destinations.signingSecretHint(destination),
                destination.getTimeoutMs(),
                destination.getMaxConcurrency(),
                destination.isPaused(),
                destination.getCreatedAt(),
                destination.getUpdatedAt());
    }
}
