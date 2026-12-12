package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.destinations.Destination;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.NullNode;

@IntegrationTest
@Transactional
class ConnectionRepositoryTests {

    private static final String FILTER_RULES =
            """
            [
              {"path": "$.type", "op": "eq", "value": "invoice.paid"},
              {"header": "X-GitHub-Event", "op": "in", "value": ["push", "release"]}
            ]
            """;
    private static final String RETRY_POLICY =
            """
            {"maxAttempts": 8, "schedule": ["10s", "30s", "2m"], "jitter": 0.2, "retryOn4xx": false}
            """;

    @Autowired private ConnectionRepository connections;

    @Autowired private SourceRepository sources;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Test
    void insertReturnsTheStoredConnection() {
        Source source = data.source("orders");
        Destination destination = data.destination();

        Connection connection =
                connections.insert(
                        new NewConnection(
                                source.getId(),
                                destination.getId(),
                                "Orders to billing",
                                data.json(FILTER_RULES),
                                data.json(RETRY_POLICY),
                                false));

        assertThat(connection.id().version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(connection.sourceId()).isEqualTo(source.getId());
        assertThat(connection.destinationId()).isEqualTo(destination.getId());
        assertThat(connection.name()).isEqualTo("Orders to billing");
        assertThat(connection.filterRules()).isEqualTo(data.json(FILTER_RULES));
        assertThat(connection.retryPolicy()).isEqualTo(data.json(RETRY_POLICY));
        assertThat(connection.enabled()).isFalse();
        assertThat(connection.createdAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(connection.updatedAt()).isEqualTo(connection.createdAt());
    }

    @Test
    void connectionCanHaveNoNameAndNoFilterRules() {
        Connection connection = data.connection(data.source("orders"), data.destination());

        Connection found = connections.findById(connection.id()).orElseThrow();
        assertThat(found.name()).isNull();
        assertThat(found.filterRules()).isNull();
    }

    @Test
    void jsonNullFilterRulesAreStoredAsNoRules() {
        Source source = data.source("orders");

        Connection connection =
                connections.insert(
                        new NewConnection(
                                source.getId(),
                                data.destination().getId(),
                                null,
                                NullNode.getInstance(),
                                data.json(RETRY_POLICY),
                                true));

        assertThat(connection.filterRules()).isNull();
        assertThat(
                        jdbc.sql("SELECT filter_rules IS NULL FROM connections WHERE id = ?")
                                .param(connection.id())
                                .query(Boolean.class)
                                .single())
                .isTrue();
    }

    @Test
    void findsAConnectionById() {
        Connection connection = data.connection(data.source("orders"), data.destination());

        assertThat(connections.findById(connection.id())).contains(connection);
        assertThat(connections.findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void findAllReturnsConnectionsOldestFirst() {
        Source source = data.source("orders");
        Connection first = data.connection(source, data.destination());
        Connection second = data.connection(source, data.destination());

        assertThat(connections.findAll()).containsSubsequence(first, second);
    }

    @Test
    void findBySourceIdReturnsOnlyThatSourcesConnections() {
        Source orders = data.source("orders");
        Source invoices = data.source("invoices");
        Destination destination = data.destination();
        Connection first = data.connection(orders, destination);
        Connection disabled = disable(data.connection(orders, data.destination()));
        data.connection(invoices, destination);

        assertThat(connections.findBySourceId(orders.getId())).containsExactly(first, disabled);
        assertThat(connections.findBySourceId(UUID.randomUUID())).isEmpty();
    }

    @Test
    void lockEnabledBySourceIdLeavesOutDisabledConnections() {
        Source orders = data.source("orders");
        Source invoices = data.source("invoices");
        Destination destination = data.destination();
        Connection first = data.connection(orders, destination);
        disable(data.connection(orders, data.destination()));
        Connection third = data.connection(orders, destination);
        data.connection(invoices, destination);

        assertThat(connections.lockEnabledBySourceId(orders.getId())).containsExactly(first, third);
        assertThat(connections.lockEnabledBySourceId(UUID.randomUUID())).isEmpty();
    }

    @Test
    void connectionThatIsEnabledAgainIsFoundAgain() {
        Source source = data.source("orders");
        Connection connection = disable(data.connection(source, data.destination()));
        assertThat(connections.lockEnabledBySourceId(source.getId())).isEmpty();

        Connection enabled =
                connections
                        .update(
                                new Connection(
                                        connection.id(),
                                        connection.sourceId(),
                                        connection.destinationId(),
                                        connection.name(),
                                        connection.filterRules(),
                                        connection.retryPolicy(),
                                        true,
                                        connection.createdAt(),
                                        connection.updatedAt()))
                        .orElseThrow();

        assertThat(connections.lockEnabledBySourceId(source.getId())).containsExactly(enabled);
    }

    @Test
    void sourceCanHaveSeveralConnectionsToTheSameDestination() {
        Source source = data.source("orders");
        Destination destination = data.destination();

        data.connection(source, destination);
        data.connection(source, destination);

        assertThat(connections.findBySourceId(source.getId())).hasSize(2);
    }

    @Test
    void updateSavesEveryChangeableField() {
        Connection connection = data.connection(data.source("orders"), data.destination());
        backdate(connection.id());
        Connection before = connections.findById(connection.id()).orElseThrow();

        Connection updated =
                connections
                        .update(
                                new Connection(
                                        connection.id(),
                                        connection.sourceId(),
                                        connection.destinationId(),
                                        "Renamed",
                                        data.json(FILTER_RULES),
                                        data.json(RETRY_POLICY),
                                        false,
                                        Instant.EPOCH,
                                        Instant.EPOCH))
                        .orElseThrow();

        assertThat(updated).isEqualTo(connections.findById(connection.id()).orElseThrow());
        assertThat(updated.name()).isEqualTo("Renamed");
        assertThat(updated.filterRules()).isEqualTo(data.json(FILTER_RULES));
        assertThat(updated.retryPolicy()).isEqualTo(data.json(RETRY_POLICY));
        assertThat(updated.enabled()).isFalse();
        assertThat(updated.createdAt())
                .as("created_at never changes")
                .isEqualTo(before.createdAt());
        assertThat(updated.updatedAt())
                .isAfter(before.updatedAt())
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void updateCanRemoveTheNameAndTheFilterRules() {
        Source source = data.source("orders");
        Connection connection =
                connections.insert(
                        new NewConnection(
                                source.getId(),
                                data.destination().getId(),
                                "Named",
                                data.json(FILTER_RULES),
                                data.json(RETRY_POLICY),
                                true));

        Connection updated =
                connections
                        .update(
                                new Connection(
                                        connection.id(),
                                        connection.sourceId(),
                                        connection.destinationId(),
                                        null,
                                        null,
                                        connection.retryPolicy(),
                                        true,
                                        connection.createdAt(),
                                        connection.updatedAt()))
                        .orElseThrow();

        assertThat(updated.name()).isNull();
        assertThat(updated.filterRules()).isNull();
    }

    @Test
    void updateDoesNotMoveAConnectionToAnotherSourceOrDestination() {
        Connection connection = data.connection(data.source("orders"), data.destination());
        Source otherSource = data.source("invoices");
        Destination otherDestination = data.destination();

        Connection updated =
                connections
                        .update(
                                new Connection(
                                        connection.id(),
                                        otherSource.getId(),
                                        otherDestination.getId(),
                                        connection.name(),
                                        connection.filterRules(),
                                        connection.retryPolicy(),
                                        connection.enabled(),
                                        connection.createdAt(),
                                        connection.updatedAt()))
                        .orElseThrow();

        assertThat(updated.sourceId()).isEqualTo(connection.sourceId());
        assertThat(updated.destinationId()).isEqualTo(connection.destinationId());
    }

    @Test
    void updateOfAMissingConnectionReturnsEmpty() {
        Connection connection = data.connection(data.source("orders"), data.destination());
        connections.delete(connection.id());

        assertThat(connections.update(connection)).isEmpty();
    }

    @Test
    void deleteRemovesTheConnection() {
        Connection connection = data.connection(data.source("orders"), data.destination());

        assertThat(connections.delete(connection.id())).isTrue();
        assertThat(connections.findById(connection.id())).isEmpty();
        assertThat(connections.delete(connection.id())).as("already gone").isFalse();
    }

    @Test
    void deletingTheSourceDeletesItsConnections() {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination());

        sources.deleteById(source.getId());
        // Written at once: the code under test reads with SQL and would not see it otherwise.
        sources.flush();

        assertThat(connections.findById(connection.id())).isEmpty();
    }

    @Test
    void insertRejectsAnUnknownSource() {
        Destination destination = data.destination();
        NewConnection connection =
                new NewConnection(
                        UUID.randomUUID(), destination.getId(), null, null, data.json("{}"), true);

        assertThatThrownBy(() -> connections.insert(connection))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void insertRejectsAnUnknownDestination() {
        Source source = data.source("orders");
        NewConnection connection =
                new NewConnection(
                        source.getId(), UUID.randomUUID(), null, null, data.json("{}"), true);

        assertThatThrownBy(() -> connections.insert(connection))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private Connection disable(Connection connection) {
        return connections
                .update(
                        new Connection(
                                connection.id(),
                                connection.sourceId(),
                                connection.destinationId(),
                                connection.name(),
                                connection.filterRules(),
                                connection.retryPolicy(),
                                false,
                                connection.createdAt(),
                                connection.updatedAt()))
                .orElseThrow();
    }

    /** Moves the row's timestamps into the past, so a later change of updated_at shows. */
    private void backdate(UUID id) {
        jdbc.sql(
                        """
                        UPDATE connections
                        SET created_at = now() - interval '1 hour',
                            updated_at = now() - interval '1 hour'
                        WHERE id = ?
                        """)
                .param(id)
                .update();
    }
}
