package org.postfly.connections;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.postfly.common.ApiError;
import org.postfly.common.ApiException;
import org.postfly.common.InvalidInputException;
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
import tools.jackson.databind.node.JsonNodeFactory;

/** The connections of the instance. A signed-in user and an API key can both do everything here. */
@RestController
@RequestMapping("/api/connections")
class ConnectionController {

    static final String NO_SUCH_CONNECTION_MESSAGE = "There is no connection with this id.";
    static final String KEPT_FOR_LIFE_MESSAGE =
            "A connection keeps its source and its destination. To send the events of a source"
                    + " somewhere else, create another connection and delete this one.";

    /** The query parameters that limit the list to the connections of one source or destination. */
    static final String OF_SOURCE = "source";

    static final String TO_DESTINATION = "destination";

    static final Set<String> PARAMETERS = Set.of(OF_SOURCE, TO_DESTINATION);

    private final ConnectionService connections;

    ConnectionController(ConnectionService connections) {
        this.connections = connections;
    }

    /**
     * A connection as the API shows it.
     *
     * @param name the name that someone gave the connection, or {@code null}
     * @param filterRules the rules that an event must match to be delivered, as a list. An empty
     *     list delivers every event.
     * @param retryPolicy how a delivery that fails is tried again, with every field written out
     * @param enabled whether the events of the source are delivered through the connection
     */
    record ConnectionView(
            UUID id,
            UUID sourceId,
            UUID destinationId,
            @Nullable String name,
            @Schema(ref = ConnectionSchemas.FILTER_RULES) JsonNode filterRules,
            @Schema(ref = ConnectionSchemas.RETRY_POLICY) JsonNode retryPolicy,
            boolean enabled,
            Instant createdAt,
            Instant updatedAt) {}

    record ConnectionList(List<ConnectionView> items) {}

    /**
     * Every connection, the oldest first.
     *
     * <ul>
     *   <li>{@code source}: the id of a source, for its connections only
     *   <li>{@code destination}: the id of a destination, for the connections to it only
     * </ul>
     */
    @GetMapping
    @Parameter(
            name = OF_SOURCE,
            in = ParameterIn.QUERY,
            schema = @Schema(type = "string", format = "uuid"))
    @Parameter(
            name = TO_DESTINATION,
            in = ParameterIn.QUERY,
            schema = @Schema(type = "string", format = "uuid"))
    ConnectionList listConnections(HttpServletRequest request) {
        QueryParams params = QueryParams.of(request, PARAMETERS);
        return new ConnectionList(
                connections.list(params.id(OF_SOURCE), params.id(TO_DESTINATION)).stream()
                        .map(this::viewOf)
                        .toList());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            content = @Content(schema = @Schema(ref = ConnectionSchemas.NEW)))
    ConnectionView createConnection(@RequestBody JsonNode body) {
        return viewOf(
                connections.create(JsonFields.of(body, ConnectionService.FIELDS_OF_A_NEW_ONE)));
    }

    @GetMapping("/{id}")
    ConnectionView getConnection(@PathVariable UUID id) {
        return viewOf(connections.find(id).orElseThrow(ConnectionController::noSuchConnection));
    }

    /** Changes the fields that the request names, and leaves the others as they are. */
    @PatchMapping("/{id}")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            content = @Content(schema = @Schema(ref = ConnectionSchemas.CHANGE)))
    ConnectionView changeConnection(@PathVariable UUID id, @RequestBody JsonNode body) {
        refuseAnotherSourceOrDestination(body);
        JsonFields fields = JsonFields.of(body, ConnectionService.FIELDS_OF_A_CHANGE);
        return viewOf(
                connections.update(id, fields).orElseThrow(ConnectionController::noSuchConnection));
    }

    /** Deletes a connection with its deliveries. The events stay. */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteConnection(@PathVariable UUID id) {
        if (!connections.delete(id)) {
            throw noSuchConnection();
        }
    }

    /**
     * Whoever names another source or destination in a change is told why that does not work, and
     * not only that the URL does not take the field.
     */
    private static void refuseAnotherSourceOrDestination(JsonNode body) {
        if (body == null || !body.isObject()) {
            return;
        }
        for (String kept : List.of(ConnectionService.SOURCE_ID, ConnectionService.DESTINATION_ID)) {
            if (body.has(kept)) {
                throw new InvalidInputException(kept, KEPT_FOR_LIFE_MESSAGE);
            }
        }
    }

    private ConnectionView viewOf(Connection connection) {
        JsonNode rules = connection.getFilterRules();
        return new ConnectionView(
                connection.getId(),
                // The ids are there without loading the source and the destination.
                connection.getSource().getId(),
                connection.getDestination().getId(),
                connection.getName(),
                rules == null ? JsonNodeFactory.instance.arrayNode() : rules,
                connections.retryPolicyOf(connection),
                connection.isEnabled(),
                connection.getCreatedAt(),
                connection.getUpdatedAt());
    }

    private static ApiException noSuchConnection() {
        return new ApiException(
                HttpStatus.NOT_FOUND, ApiError.NOT_FOUND, NO_SUCH_CONNECTION_MESSAGE);
    }
}
