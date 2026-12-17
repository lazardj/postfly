package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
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
            {"maxAttempts": 3, "schedule": ["5s", "1m"], "jitter": 0.5, "retryOn4xx": true}
            """;

    @Autowired private ConnectionRepository connections;

    @Autowired private SourceRepository sources;

    @Autowired private DestinationRepository destinations;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private EntityManager entityManager;

    @Test
    void savedConnectionIsReadBackWithEveryField() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        Connection connection = new Connection(source, destination);
        connection.rename("Orders to billing");
        connection.setFilterRules(data.json(FILTER_RULES));
        connection.setRetryPolicy(data.json(RETRY_POLICY));
        connection.setEnabled(false);

        UUID id = connections.saveAndFlush(connection).getId();

        Connection found = reload(id);
        assertThat(found).as("read from the database, not from memory").isNotSameAs(connection);
        assertThat(found.getId().version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(found.getSource().getId()).isEqualTo(source.getId());
        assertThat(found.getDestination().getId()).isEqualTo(destination.getId());
        assertThat(found.getName()).isEqualTo("Orders to billing");
        assertThat(found.getFilterRules()).isEqualTo(data.json(FILTER_RULES));
        assertThat(found.getRetryPolicy()).isEqualTo(data.json(RETRY_POLICY));
        assertThat(found.isEnabled()).isFalse();
        assertThat(found.getCreatedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(found.getUpdatedAt())
                .as("a new connection was last changed when it was created")
                .isCloseTo(found.getCreatedAt(), within(1, ChronoUnit.SECONDS));
    }

    @Test
    void savedConnectionCarriesTheTimesThatWereStored() {
        Connection connection = data.connection(data.source("orders"), data.destination());

        Connection found = reload(connection.getId());
        assertThat(connection.getCreatedAt()).isEqualTo(found.getCreatedAt());
        assertThat(connection.getUpdatedAt()).isEqualTo(found.getUpdatedAt());
    }

    @Test
    void newConnectionIsEnabledHasNoNameMatchesEveryEventAndRetriesWithTheDefaultPolicy() {
        Connection connection = new Connection(data.source("orders"), data.destination());

        UUID id = connections.saveAndFlush(connection).getId();

        Connection found = reload(id);
        assertThat(found.getName()).isNull();
        assertThat(found.getFilterRules()).isNull();
        assertThat(found.getRetryPolicy()).isEqualTo(RetryPolicy.DEFAULT.toJson());
        assertThat(found.isEnabled()).isTrue();
        assertThat(filterRulesColumnIsNull(id)).isTrue();
    }

    @Test
    void newConnectionsDoNotShareTheirDefaultRetryPolicy() {
        Source source = data.source("orders");
        Connection first = new Connection(source, data.destination());
        Connection second = new Connection(source, data.destination());

        assertThat(first.getRetryPolicy())
                .as("a change to one must not reach the other")
                .isNotSameAs(second.getRetryPolicy());
    }

    /** The table and the class give the same values where both have a default. */
    @Test
    void connectionStoredWithSqlIsReadWithTheDefaultsOfTheTable() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        UUID id =
                jdbc.sql(
                                """
                                INSERT INTO connections (source_id, destination_id, retry_policy)
                                VALUES (?, ?, '{}')
                                RETURNING id
                                """)
                        .params(source.getId(), destination.getId())
                        .query(UUID.class)
                        .single();

        Connection found = reload(id);
        assertThat(found.getId().version()).isEqualTo(7);
        assertThat(found.isEnabled())
                .isEqualTo(new Connection(source, destination).isEnabled())
                .isTrue();
        assertThat(found.getRetryPolicy()).isEqualTo(data.json("{}"));
        assertThat(found.getCreatedAt()).isNotNull();
        assertThat(found.getUpdatedAt()).isNotNull();
    }

    @Test
    void jsonNullFilterRulesAreStoredAsNoRules() {
        Connection connection = new Connection(data.source("orders"), data.destination());
        connection.setFilterRules(NullNode.getInstance());

        UUID id = connections.saveAndFlush(connection).getId();

        assertThat(filterRulesColumnIsNull(id)).isTrue();
        assertThat(reload(id).getFilterRules()).isNull();
    }

    @Test
    void filterRulesAndRetryPolicyAreStoredAsJson() {
        Connection connection = new Connection(data.source("orders"), data.destination());
        connection.setFilterRules(data.json(FILTER_RULES));
        connection.setRetryPolicy(data.json(RETRY_POLICY));
        UUID id = connections.saveAndFlush(connection).getId();

        assertThat(
                        jdbc.sql(
                                        """
                                        SELECT (filter_rules -> 0 ->> 'path')
                                            || ' ' || (retry_policy ->> 'maxAttempts')
                                        FROM connections
                                        WHERE id = ?
                                        """)
                                .param(id)
                                .query(String.class)
                                .single())
                .isEqualTo("$.type 3");
    }

    @Test
    void findsAConnectionById() {
        UUID id = data.connection(data.source("orders"), data.destination()).getId();
        entityManager.clear();

        assertThat(connections.findById(id)).get().extracting(Connection::getId).isEqualTo(id);
        assertThat(connections.findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void listsConnectionsOldestFirst() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        List<UUID> created = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            created.add(data.connection(source, destination).getId());
        }
        entityManager.clear();

        assertThat(connections.findAllByOrderById())
                .extracting(Connection::getId)
                .containsSubsequence(created);
    }

    @Test
    void listsTheConnectionsOfOneSourceOldestFirstAndAlsoTheDisabledOnes() {
        Source orders = data.source("orders");
        Source invoices = data.source("invoices");
        Destination destination = data.destination();
        List<UUID> ofOrders = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            ofOrders.add(data.connection(orders, destination, null, i % 2 == 0).getId());
            data.connection(invoices, destination);
        }
        entityManager.clear();

        assertThat(connections.findBySourceIdOrderById(orders.getId()))
                .extracting(Connection::getId)
                .containsExactlyElementsOf(ofOrders);
        assertThat(connections.findBySourceIdOrderById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void listsTheConnectionsToOneDestinationOldestFirstAndAlsoTheDisabledOnes() {
        Source source = data.source("orders");
        Destination billing = data.destination();
        Destination shipping = data.destination();
        List<UUID> toBilling = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            toBilling.add(data.connection(source, billing, null, i % 2 == 0).getId());
            data.connection(source, shipping);
        }
        storeAgainNewestFirst(toBilling);
        entityManager.clear();

        assertThat(connections.findByDestinationIdOrderById(billing.getId()))
                .extracting(Connection::getId)
                .containsExactlyElementsOf(toBilling);
        assertThat(connections.findByDestinationIdOrderById(source.getId()))
                .as("the id of a source is not that of a destination")
                .isEmpty();
        assertThat(connections.findByDestinationIdOrderById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void listsTheConnectionsFromOneSourceToOneDestinationOldestFirst() {
        Source orders = data.source("orders");
        Source invoices = data.source("invoices");
        Destination billing = data.destination();
        Destination shipping = data.destination();
        List<UUID> fromOrdersToBilling = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            fromOrdersToBilling.add(data.connection(orders, billing, null, i % 2 == 0).getId());
            data.connection(orders, shipping);
            data.connection(invoices, billing);
        }
        storeAgainNewestFirst(fromOrdersToBilling);
        entityManager.clear();

        assertThat(
                        connections.findBySourceIdAndDestinationIdOrderById(
                                orders.getId(), billing.getId()))
                .extracting(Connection::getId)
                .containsExactlyElementsOf(fromOrdersToBilling);
        assertThat(
                        connections.findBySourceIdAndDestinationIdOrderById(
                                invoices.getId(), shipping.getId()))
                .as("both have connections, but none to each other")
                .isEmpty();
        assertThat(
                        connections.findBySourceIdAndDestinationIdOrderById(
                                billing.getId(), orders.getId()))
                .as("the other way round")
                .isEmpty();
    }

    @Test
    void lockByIdReadsTheConnectionAsItIsStored() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        Connection connection = new Connection(source, destination);
        connection.rename("Orders to billing");
        connection.setFilterRules(data.json(FILTER_RULES));
        connection.setRetryPolicy(data.json(RETRY_POLICY));
        connection.setEnabled(false);
        UUID id = connections.saveAndFlush(connection).getId();
        UUID other = data.connection(source, destination).getId();
        entityManager.clear();

        Connection locked = connections.lockById(id).orElseThrow();

        assertThat(locked.getId()).isEqualTo(id).isNotEqualTo(other);
        assertThat(locked.getSource().getId()).isEqualTo(source.getId());
        assertThat(locked.getDestination().getId()).isEqualTo(destination.getId());
        assertThat(locked.getName()).isEqualTo("Orders to billing");
        assertThat(locked.getFilterRules()).isEqualTo(data.json(FILTER_RULES));
        assertThat(locked.getRetryPolicy()).isEqualTo(data.json(RETRY_POLICY));
        assertThat(locked.isEnabled()).as("a disabled connection can be changed").isFalse();
        assertThat(locked.getCreatedAt()).isEqualTo(connection.getCreatedAt());
        assertThat(locked.getUpdatedAt()).isEqualTo(connection.getUpdatedAt());
        assertThat(connections.lockById(UUID.randomUUID())).isEmpty();
    }

    /** What is read under the lock is the connection that Hibernate saves changes of. */
    @Test
    void changeOfALockedConnectionIsSaved() {
        UUID id = data.connection(data.source("orders"), data.destination()).getId();
        entityManager.clear();

        Connection locked = connections.lockById(id).orElseThrow();
        locked.rename("Renamed");
        locked.setEnabled(false);

        Connection found = reload(id);
        assertThat(found.getName()).isEqualTo("Renamed");
        assertThat(found.isEnabled()).isFalse();
    }

    @Test
    void lockEnabledBySourceIdReturnsTheEnabledConnectionsOfTheSourceOldestFirst() {
        Source orders = data.source("orders");
        Source invoices = data.source("invoices");
        Destination destination = data.destination();
        List<UUID> enabledOfOrders = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            enabledOfOrders.add(data.connection(orders, destination).getId());
            data.connection(orders, destination, null, false);
            data.connection(invoices, destination);
        }
        storeAgainNewestFirst(enabledOfOrders);
        entityManager.clear();

        assertThat(connections.lockEnabledBySourceId(orders.getId()))
                .extracting(Connection::getId)
                .containsExactlyElementsOf(enabledOfOrders);
        assertThat(connections.lockEnabledBySourceId(UUID.randomUUID())).isEmpty();
    }

    @Test
    void lockEnabledBySourceIdReadsEveryField() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        Connection connection = new Connection(source, destination);
        connection.rename("Orders to billing");
        connection.setFilterRules(data.json(FILTER_RULES));
        connection.setRetryPolicy(data.json(RETRY_POLICY));
        UUID id = connections.saveAndFlush(connection).getId();
        entityManager.clear();

        Connection found = connections.lockEnabledBySourceId(source.getId()).getFirst();

        assertThat(found.getId()).isEqualTo(id);
        assertThat(found.getSource().getId()).isEqualTo(source.getId());
        assertThat(found.getDestination().getId()).isEqualTo(destination.getId());
        assertThat(found.getName()).isEqualTo("Orders to billing");
        assertThat(found.getFilterRules()).isEqualTo(data.json(FILTER_RULES));
        assertThat(found.getRetryPolicy()).isEqualTo(data.json(RETRY_POLICY));
        assertThat(found.isEnabled()).isTrue();
        assertThat(found.getCreatedAt()).isEqualTo(connection.getCreatedAt());
        assertThat(found.getUpdatedAt()).isEqualTo(connection.getUpdatedAt());
    }

    /**
     * Routing an event asks every connection for the id of its destination. That must not cost a
     * query per connection.
     */
    @Test
    void idsOfSourceAndDestinationAreReadWithoutLoadingThem() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        UUID id = data.connection(source, destination).getId();
        entityManager.clear();

        Connection locked = connections.lockEnabledBySourceId(source.getId()).getFirst();
        assertThat(locked.getSource().getId()).isEqualTo(source.getId());
        assertThat(locked.getDestination().getId()).isEqualTo(destination.getId());
        assertThat(Hibernate.isInitialized(locked.getSource())).isFalse();
        assertThat(Hibernate.isInitialized(locked.getDestination())).isFalse();

        entityManager.clear();
        Connection found = connections.findById(id).orElseThrow();
        assertThat(found.getSource().getId()).isEqualTo(source.getId());
        assertThat(found.getDestination().getId()).isEqualTo(destination.getId());
        assertThat(Hibernate.isInitialized(found.getSource())).isFalse();
        assertThat(Hibernate.isInitialized(found.getDestination())).isFalse();
    }

    @Test
    void sourceAndDestinationAreLoadedWhenTheyAreRead() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        UUID id = data.connection(source, destination).getId();

        Connection found = reload(id);

        assertThat(found.getSource().getSlug()).isEqualTo("orders");
        assertThat(found.getDestination().getUrl()).isEqualTo(destination.getUrl());
    }

    @Test
    void connectionThatIsEnabledAgainIsFoundAgain() {
        Source source = data.source("orders");
        Connection connection = data.connection(source, data.destination(), null, false);
        assertThat(connections.lockEnabledBySourceId(source.getId())).isEmpty();

        connection.setEnabled(true);
        connections.saveAndFlush(connection);

        entityManager.clear();
        assertThat(connections.lockEnabledBySourceId(source.getId()))
                .extracting(Connection::getId)
                .containsExactly(connection.getId());
    }

    @Test
    void sourceCanHaveSeveralConnectionsToTheSameDestination() {
        Source source = data.source("orders");
        Destination destination = data.destination();

        data.connection(source, destination);
        data.connection(source, destination);

        entityManager.clear();
        assertThat(connections.findBySourceIdOrderById(source.getId()))
                .hasSize(2)
                .allSatisfy(connection ->
                        assertThat(connection.getDestination().getId())
                                .isEqualTo(destination.getId()));
    }

    @Test
    void changesAreSavedWithANewUpdateTime() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        UUID id = data.connection(source, destination).getId();
        backdate(id);
        Connection connection = reload(id);
        Instant createdAt = connection.getCreatedAt();
        Instant updatedAt = connection.getUpdatedAt();

        connection.rename("Renamed");
        connection.setFilterRules(data.json(FILTER_RULES));
        connection.setRetryPolicy(data.json(RETRY_POLICY));
        connection.setEnabled(false);
        connections.saveAndFlush(connection);

        Connection found = reload(id);
        assertThat(found.getName()).isEqualTo("Renamed");
        assertThat(found.getFilterRules()).isEqualTo(data.json(FILTER_RULES));
        assertThat(found.getRetryPolicy()).isEqualTo(data.json(RETRY_POLICY));
        assertThat(found.isEnabled()).isFalse();
        assertThat(found.getSource().getId()).isEqualTo(source.getId());
        assertThat(found.getDestination().getId()).isEqualTo(destination.getId());
        assertThat(found.getCreatedAt()).as("created_at never changes").isEqualTo(createdAt);
        assertThat(createdAt).isBefore(Instant.now().minus(50, ChronoUnit.MINUTES));
        assertThat(found.getUpdatedAt())
                .isAfter(updatedAt)
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void connectionThatWasNotChangedKeepsItsUpdateTime() {
        Connection created = new Connection(data.source("orders"), data.destination());
        created.rename("Orders to billing");
        created.setFilterRules(data.json(FILTER_RULES));
        created.setRetryPolicy(data.json(RETRY_POLICY));
        UUID id = connections.saveAndFlush(created).getId();
        backdate(id);
        Connection connection = reload(id);
        Instant updatedAt = connection.getUpdatedAt();

        connection.rename("Orders to billing");
        connection.setFilterRules(data.json(FILTER_RULES));
        connection.setRetryPolicy(data.json(RETRY_POLICY));
        connection.setEnabled(true);
        connections.saveAndFlush(connection);

        assertThat(reload(id).getUpdatedAt()).isEqualTo(updatedAt);
    }

    @Test
    void nameAndFilterRulesCanBeRemoved() {
        Connection connection = new Connection(data.source("orders"), data.destination());
        connection.rename("Named");
        connection.setFilterRules(data.json(FILTER_RULES));
        UUID id = connections.saveAndFlush(connection).getId();

        Connection loaded = reload(id);
        loaded.rename(null);
        loaded.setFilterRules(null);
        connections.saveAndFlush(loaded);

        Connection found = reload(id);
        assertThat(found.getName()).isNull();
        assertThat(found.getFilterRules()).isNull();
        assertThat(filterRulesColumnIsNull(id)).isTrue();
    }

    @Test
    void deleteWithIdRemovesTheConnectionAndSaysWhetherThereWasOne() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        UUID id = data.connection(source, destination).getId();
        UUID other = data.connection(source, destination).getId();

        assertThat(connections.deleteWithId(id)).isEqualTo(1);

        assertThat(connections.findById(id))
                .as("also not from what was read before the deletion")
                .isEmpty();
        assertThat(countRows(id)).isZero();
        assertThat(countRows(other)).as("the other connection stays").isEqualTo(1);
        assertThat(connections.deleteWithId(id)).as("already gone").isZero();
        assertThat(connections.deleteWithId(UUID.randomUUID())).isZero();
    }

    /**
     * The deletion makes Hibernate forget what it has read, so that a deleted connection is not
     * found there afterwards. A change that was made before, and not written yet, must not be
     * forgotten with it.
     */
    @Test
    void deleteWithIdFirstWritesWhatWasChangedBefore() {
        Source source = data.source("orders");
        UUID id = data.connection(source, data.destination()).getId();
        source.rename("Renamed just before");

        connections.deleteWithId(id);

        assertThat(
                        jdbc.sql("SELECT name FROM sources WHERE id = ?")
                                .param(source.getId())
                                .query(String.class)
                                .single())
                .isEqualTo("Renamed just before");
    }

    @Test
    void deletingTheSourceDeletesItsConnections() {
        Source source = data.source("orders");
        UUID id = data.connection(source, data.destination()).getId();
        // A deletion does not have the connection in memory. Only the database knows about it.
        entityManager.clear();

        sources.deleteById(source.getId());
        sources.flush();

        entityManager.clear();
        assertThat(connections.findById(id)).isEmpty();
        assertThat(countRows(id)).isZero();
    }

    @Test
    void connectionToAnUnknownSourceIsRefused() {
        Source unknown = sources.getReferenceById(UUID.randomUUID());
        Connection connection = new Connection(unknown, data.destination());

        assertThatThrownBy(() -> connections.saveAndFlush(connection))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void connectionToAnUnknownDestinationIsRefused() {
        Destination unknown = destinations.getReferenceById(UUID.randomUUID());
        Connection connection = new Connection(data.source("orders"), unknown);

        assertThatThrownBy(() -> connections.saveAndFlush(connection))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    /** Reads the connection from the database again, and not from what the test already holds. */
    private Connection reload(UUID id) {
        entityManager.flush();
        entityManager.clear();
        return connections.findById(id).orElseThrow();
    }

    /**
     * Takes the rows out and puts them back in, the newest first. After that they lie in the table
     * in the opposite order, and that is the order in which a query returns them if it does not
     * sort.
     */
    private void storeAgainNewestFirst(List<UUID> ids) {
        for (UUID id : ids.reversed()) {
            jdbc.sql(
                            """
                            WITH taken AS (DELETE FROM connections WHERE id = ? RETURNING *)
                            INSERT INTO connections SELECT * FROM taken
                            """)
                    .param(id)
                    .update();
        }
    }

    private boolean filterRulesColumnIsNull(UUID id) {
        return jdbc.sql("SELECT filter_rules IS NULL FROM connections WHERE id = ?")
                .param(id)
                .query(Boolean.class)
                .single();
    }

    private long countRows(UUID id) {
        return jdbc.sql("SELECT count(*) FROM connections WHERE id = ?")
                .param(id)
                .query(Long.class)
                .single();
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
