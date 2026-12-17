package org.postfly.sources;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.postfly.common.ApiError;
import org.postfly.common.ApiException;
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
 * The sources of the instance. A signed-in user and an API key can both do everything here.
 *
 * <p>No answer has the secret of a source, but the one that makes a new secret. Every other answer
 * says whether the source has one, and shows its end.
 */
@RestController
@RequestMapping("/api/sources")
class SourceController {

    static final String NO_SUCH_SOURCE_MESSAGE = "There is no source with this id.";
    static final String ROTATE_TAKES_NO_FIELDS_MESSAGE =
            "This URL takes no fields: Postfly makes the new secret itself. To give a source a"
                    + " secret of your own, change the source and name the secret.";

    private final SourceService sources;

    SourceController(SourceService sources) {
        this.sources = sources;
    }

    /**
     * A source as the API shows it: without its secret.
     *
     * @param slug the last part of the URL that takes the source's webhooks: {@code /in/{slug}}
     * @param verifierConfig the options of the verifier, a JSON object that can be empty
     * @param secretSet whether the source has a secret
     * @param secretHint the last characters of the secret, to recognize it by, or {@code null}:
     *     there is no secret, or it is too short to show a part of
     * @param dedupeHeader the header that tells webhooks apart, or {@code null} if the dedupe mode
     *     is not {@code header}
     */
    record SourceView(
            UUID id,
            String slug,
            String name,
            String verifier,
            @Schema(ref = SourceSchemas.VERIFIER_CONFIG) JsonNode verifierConfig,
            boolean secretSet,
            @Nullable String secretHint,
            @Schema(ref = SourceSchemas.DEDUPE_MODE) String dedupeMode,
            @Nullable String dedupeHeader,
            boolean enabled,
            Instant createdAt,
            Instant updatedAt) {}

    /**
     * The answer to the request that makes a new secret, and the only one that holds a secret.
     *
     * @param secret the new secret itself, to enter where the webhooks are sent from
     */
    record SourceWithSecretView(
            UUID id,
            String slug,
            String name,
            String verifier,
            @Schema(ref = SourceSchemas.VERIFIER_CONFIG) JsonNode verifierConfig,
            boolean secretSet,
            @Nullable String secretHint,
            String secret,
            @Schema(ref = SourceSchemas.DEDUPE_MODE) String dedupeMode,
            @Nullable String dedupeHeader,
            boolean enabled,
            Instant createdAt,
            Instant updatedAt) {

        /** Without the secret, so that it cannot get into a log by accident. */
        @Override
        public String toString() {
            return "SourceWithSecretView[id=%s, secret=(not shown)]".formatted(id);
        }
    }

    record SourceList(List<SourceView> items) {}

    /** Every source, the oldest first. */
    @GetMapping
    SourceList listSources(HttpServletRequest request) {
        QueryParams.takesNone(request);
        return new SourceList(sources.list().stream().map(this::viewOf).toList());
    }

    /** Creates a source. Its webhooks go to {@code /in/{slug}} from then on. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            content = @Content(schema = @Schema(ref = SourceSchemas.NEW)))
    SourceView createSource(@RequestBody JsonNode body) {
        return viewOf(sources.create(JsonFields.of(body, SourceService.FIELDS)));
    }

    @GetMapping("/{id}")
    SourceView getSource(@PathVariable UUID id) {
        return viewOf(sources.find(id).orElseThrow(SourceController::noSuchSource));
    }

    /** Changes the fields that the request names, and leaves the others as they are. */
    @PatchMapping("/{id}")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            content = @Content(schema = @Schema(ref = SourceSchemas.CHANGE)))
    SourceView changeSource(@PathVariable UUID id, @RequestBody JsonNode body) {
        JsonFields fields = JsonFields.of(body, SourceService.FIELDS);
        return viewOf(sources.update(id, fields).orElseThrow(SourceController::noSuchSource));
    }

    /** Deletes the source with its connections, its events and their deliveries. */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteSource(@PathVariable UUID id) {
        if (!sources.delete(id)) {
            throw noSuchSource();
        }
    }

    /**
     * Gives the source a new random secret, in place of the one it has, and shows it this once. For
     * a provider where the secret is chosen by whoever sets the webhook up, such as GitHub. Where
     * the provider makes the secret, as Stripe does, the source is given that one with a change.
     */
    @PostMapping("/{id}/rotate-secret")
    SourceWithSecretView rotateSourceSecret(
            @PathVariable UUID id,
            @Parameter(hidden = true) @RequestBody(required = false) JsonNode body) {
        JsonFields.takesNone(body, ROTATE_TAKES_NO_FIELDS_MESSAGE);
        SourceService.WithNewSecret rotated =
                sources.rotateSecret(id).orElseThrow(SourceController::noSuchSource);
        SourceView view = viewOf(rotated.source());
        return new SourceWithSecretView(
                view.id(),
                view.slug(),
                view.name(),
                view.verifier(),
                view.verifierConfig(),
                view.secretSet(),
                view.secretHint(),
                rotated.secret(),
                view.dedupeMode(),
                view.dedupeHeader(),
                view.enabled(),
                view.createdAt(),
                view.updatedAt());
    }

    private SourceView viewOf(Source source) {
        return new SourceView(
                source.getId(),
                source.getSlug(),
                source.getName(),
                source.getVerifier(),
                source.getVerifierConfig(),
                source.getSecret() != null,
                sources.secretHint(source),
                source.getDedupeMode().dbValue(),
                source.getDedupeHeader(),
                source.isEnabled(),
                source.getCreatedAt(),
                source.getUpdatedAt());
    }

    private static ApiException noSuchSource() {
        return new ApiException(HttpStatus.NOT_FOUND, ApiError.NOT_FOUND, NO_SUCH_SOURCE_MESSAGE);
    }
}
