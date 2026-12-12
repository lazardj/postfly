package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.InvalidInputException;
import org.postfly.connections.filter.InvalidFilterRulesException;
import org.postfly.destinations.Destination;
import org.postfly.destinations.DestinationRepository;
import org.postfly.sources.Source;
import org.postfly.sources.SourceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@IntegrationTest
@Transactional
class ConnectionServiceTests {

    private static final String RULES =
            """
            [
              {"path": "$.type", "op": "eq", "value": "invoice.paid"},
              {"header": "X-GitHub-Event", "op": "in", "value": ["push", "release"]}
            ]
            """;

    @Autowired private ConnectionService service;

    @Autowired private ConnectionRepository connections;

    @Autowired private DestinationRepository destinations;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Autowired private EntityManager entityManager;

    @Autowired private TransactionTemplate transaction;

    @Test
    void createsAConnectionWithTheDefaults() {
        Source source = data.source("orders");
        Destination destination = data.destination();

        Connection created =
                service.create(
                        source.getId(), destination.getId(), settings(null, null, null, true));

        Connection found = reload(created.getId());
        assertThat(found.getSource().getId()).isEqualTo(source.getId());
        assertThat(found.getDestination().getId()).isEqualTo(destination.getId());
        assertThat(found.getName()).isNull();
        assertThat(found.getFilterRules()).isNull();
        assertThat(found.getRetryPolicy()).isEqualTo(RetryPolicy.DEFAULT.toJson());
        assertThat(found.isEnabled()).isTrue();
    }

    @Test
    void createsAConnectionWithItsOwnSettings() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        String policy =
                "{\"maxAttempts\": 3, \"schedule\": [\"5s\"], \"jitter\": 0.5, \"retryOn4xx\":"
                        + " true}";

        Connection created =
                service.create(
                        source.getId(),
                        destination.getId(),
                        settings("Paid invoices", RULES, policy, false));

        Connection found = reload(created.getId());
        assertThat(found.getName()).isEqualTo("Paid invoices");
        assertThat(found.getFilterRules()).isEqualTo(data.json(RULES));
        assertThat(found.getRetryPolicy()).isEqualTo(data.json(policy));
        assertThat(found.isEnabled()).isFalse();
    }

    @Test
    void createdConnectionIsReturnedAsItWasStored() {
        Source source = data.source("orders");
        Destination destination = data.destination();

        Connection created =
                service.create(
                        source.getId(),
                        destination.getId(),
                        settings(" Paid invoices ", RULES, "{\"maxAttempts\": 3}", false));

        Connection found = reload(created.getId());
        assertThat(created.getSource().getId()).isEqualTo(source.getId());
        assertThat(created.getDestination().getId()).isEqualTo(destination.getId());
        assertThat(created.getName()).isEqualTo(found.getName()).isEqualTo("Paid invoices");
        assertThat(created.getFilterRules()).isEqualTo(found.getFilterRules());
        assertThat(created.getRetryPolicy()).isEqualTo(found.getRetryPolicy());
        assertThat(created.isEnabled()).isEqualTo(found.isEnabled()).isFalse();
        assertThat(created.getCreatedAt()).isEqualTo(found.getCreatedAt());
        assertThat(created.getUpdatedAt()).isEqualTo(found.getUpdatedAt());
    }

    /** The stored policy shows what applies, also where the default was taken. */
    @Test
    void storesTheRetryPolicyWithEveryFieldWrittenOut() {
        Connection created = create(settings(null, null, "{\"maxAttempts\": 3}", true));

        assertThat(reload(created.getId()).getRetryPolicy())
                .isEqualTo(
                        data.json(
                                """
                                {"maxAttempts": 3,
                                 "schedule": ["10s", "30s", "2m", "10m", "1h", "6h", "12h"],
                                 "jitter": 0.2,
                                 "retryOn4xx": false}
                                """));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "null"})
    void storesNoFilterRulesWhenTheListIsEmpty(String rules) {
        Connection created = create(settings(null, rules, null, true));

        assertThat(created.getFilterRules()).isNull();
        assertThat(filterRulesColumnIsNull(created)).isTrue();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            ignoreLeadingAndTrailingWhitespace = false,
            value = {"  Orders to billing  |Orders to billing", "x|x", "   |", "|"})
    void storesTheNameWithoutSpacesAroundIt(String given, String stored) {
        Connection created = create(settings(given, null, null, true));

        assertThat(created.getName()).isEqualTo(stored);
        assertThat(reload(created.getId()).getName()).isEqualTo(stored);
    }

    @Test
    void nameCanBe200CharactersLong() {
        Connection created = create(settings("n".repeat(200), null, null, true));

        assertThat(reload(created.getId()).getName()).hasSize(200);
        assertRefused(
                () -> create(settings("n".repeat(201), null, null, true)),
                "name",
                "The name can be at most 200 characters long");
    }

    @Test
    void sameSourceAndDestinationCanBeConnectedTwice() {
        Source source = data.source("orders");
        Destination destination = data.destination();

        Connection first =
                service.create(
                        source.getId(), destination.getId(), settings("A", null, null, true));
        Connection second =
                service.create(
                        source.getId(), destination.getId(), settings("B", RULES, null, true));

        entityManager.clear();
        assertThat(service.listForSource(source.getId()))
                .extracting(Connection::getId, Connection::getName)
                .containsExactly(tuple(first.getId(), "A"), tuple(second.getId(), "B"));
    }

    @Test
    void refusesFilterRulesThatCannotBeUsedAndStoresNothing() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        String rules = "[{\"path\": \"$.type\", \"op\": \"equals\", \"value\": \"a\"}]";

        assertThatThrownBy(() ->
                        service.create(
                                source.getId(),
                                destination.getId(),
                                settings(null, rules, null, true)))
                .isInstanceOf(InvalidFilterRulesException.class)
                .hasMessageStartingWith("Rule 1: \"op\" must be one of");
        assertThat(service.list()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"a\"}",
                "[{\"path\": \"type\", \"op\": \"exists\"}]",
                "[{\"path\": \"$.items[*].sku\", \"op\": \"exists\"}]",
                "[{\"path\": \"$.a\", \"op\": \"gt\", \"value\": \"1\"}]",
                "[{\"header\": \"X A\", \"op\": \"exists\"}]",
            })
    void refusesEveryKindOfBrokenFilterRules(String rules) {
        assertRefused(() -> create(settings(null, rules, null, true)), "filterRules", "");
        assertThat(service.list()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "[]",
                "{\"maxAttempts\": 0}",
                "{\"schedule\": [\"soon\"]}",
                "{\"jitter\": 2}",
                "{\"retryOn4xx\": \"yes\"}",
                "{\"backoff\": 2}",
            })
    void refusesARetryPolicyThatCannotBeUsedAndStoresNothing(String policy) {
        assertRefused(() -> create(settings(null, null, policy, true)), "retryPolicy", "");
        assertThat(service.list()).isEmpty();
    }

    @Test
    void refusesASourceThatDoesNotExist() {
        Destination destination = data.destination();

        assertRefused(
                () ->
                        service.create(
                                UUID.randomUUID(),
                                destination.getId(),
                                settings(null, null, null, true)),
                "sourceId",
                "There is no source with this id");
        assertRefused(
                () -> service.create(null, destination.getId(), settings(null, null, null, true)),
                "sourceId",
                "There is no source with this id");
        assertThat(service.list()).isEmpty();
    }

    @Test
    void refusesADestinationThatDoesNotExist() {
        Source source = data.source("orders");

        assertRefused(
                () ->
                        service.create(
                                source.getId(),
                                UUID.randomUUID(),
                                settings(null, null, null, true)),
                "destinationId",
                "There is no destination with this id");
        assertRefused(
                () -> service.create(source.getId(), null, settings(null, null, null, true)),
                "destinationId",
                "There is no destination with this id");
        assertThat(service.list()).isEmpty();
    }

    /**
     * The source is deleted between the check and the insert. That moment cannot be hit on purpose,
     * so the check is made to say that a source exists that the database does not have.
     */
    @Test
    void refusesWhenTheSourceDisappearsWhileTheConnectionIsCreated() {
        Source gone = data.source("orders");
        // With SQL, as another session would do it: what this one has read does not notice.
        jdbc.sql("DELETE FROM sources WHERE id = ?").param(gone.getId()).update();
        SourceRepository claimsItExists = mock(SourceRepository.class);
        when(claimsItExists.findById(any())).thenReturn(Optional.of(gone));
        ConnectionService racing =
                new ConnectionService(connections, claimsItExists, destinations, transaction);
        Destination destination = data.destination();

        assertRefused(
                () ->
                        racing.create(
                                gone.getId(),
                                destination.getId(),
                                settings(null, null, null, true)),
                null,
                "The source or the destination does not exist any more");
    }

    @Test
    void updateReplacesTheSettingsAndKeepsSourceAndDestination() {
        Source source = data.source("orders");
        Destination destination = data.destination();
        UUID id =
                service.create(
                                source.getId(),
                                destination.getId(),
                                settings("Old", null, null, true))
                        .getId();
        backdate(id);
        Instant createdAt = reload(id).getCreatedAt();

        Optional<Connection> updated =
                service.update(id, settings(" New ", RULES, "{\"maxAttempts\": 2}", false));

        assertThat(updated).isPresent();
        Connection found = reload(id);
        assertThat(found.getSource().getId()).isEqualTo(source.getId());
        assertThat(found.getDestination().getId()).isEqualTo(destination.getId());
        assertThat(found.getName()).isEqualTo("New");
        assertThat(found.getFilterRules()).isEqualTo(data.json(RULES));
        assertThat(found.getRetryPolicy().get("maxAttempts").intValue()).isEqualTo(2);
        assertThat(found.getRetryPolicy().get("jitter").doubleValue()).isEqualTo(0.2);
        assertThat(found.isEnabled()).isFalse();
        assertThat(found.getCreatedAt()).as("created_at never changes").isEqualTo(createdAt);
        assertThat(createdAt).isBefore(Instant.now().minus(50, ChronoUnit.MINUTES));
        assertThat(found.getUpdatedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        Connection returned = updated.get();
        assertThat(returned.getId()).isEqualTo(id);
        assertThat(returned.getName()).isEqualTo("New");
        assertThat(returned.getFilterRules()).isEqualTo(found.getFilterRules());
        assertThat(returned.getRetryPolicy()).isEqualTo(found.getRetryPolicy());
        assertThat(returned.isEnabled()).isFalse();
        assertThat(returned.getCreatedAt()).isEqualTo(found.getCreatedAt());
        assertThat(returned.getUpdatedAt()).isEqualTo(found.getUpdatedAt());
    }

    @Test
    void updateCanTakeTheFilterRulesAwayAndGoBackToTheDefaultPolicy() {
        Connection created = create(settings("Paid", RULES, "{\"maxAttempts\": 2}", true));

        service.update(created.getId(), settings(null, null, null, true)).orElseThrow();

        Connection found = reload(created.getId());
        assertThat(found.getName()).isNull();
        assertThat(found.getFilterRules()).isNull();
        assertThat(filterRulesColumnIsNull(found)).isTrue();
        assertThat(found.getRetryPolicy()).isEqualTo(RetryPolicy.DEFAULT.toJson());
    }

    @Test
    void updateOfAConnectionThatDoesNotExistChangesNothing() {
        create(settings("Kept", null, null, true));

        assertThat(service.update(UUID.randomUUID(), settings("Other", null, null, false)))
                .isEmpty();
        entityManager.clear();
        assertThat(service.list()).extracting(Connection::getName).containsExactly("Kept");
    }

    @Test
    void updateWithoutAnIdChangesNothing() {
        create(settings("Kept", null, null, true));

        assertThat(service.update(null, settings("Other", null, null, false))).isEmpty();
        entityManager.clear();
        assertThat(service.list()).extracting(Connection::getName).containsExactly("Kept");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "[{\"path\": \"$.type\", \"op\": \"like\", \"value\": \"a\"}] | | filterRules",
                " | {\"maxAttempts\": 1000} | retryPolicy",
            })
    void updateWithASettingThatCannotBeUsedChangesNothing(
            String rules, String policy, String field) {
        UUID id = create(settings("Kept", RULES, "{\"maxAttempts\": 2}", true)).getId();

        assertRefused(
                () -> service.update(id, settings("Changed", rules, policy, false)), field, "");
        Connection found = reload(id);
        assertThat(found.getName()).isEqualTo("Kept");
        assertThat(found.getFilterRules()).isEqualTo(data.json(RULES));
        assertThat(found.getRetryPolicy().get("maxAttempts").intValue()).isEqualTo(2);
        assertThat(found.isEnabled()).isTrue();
    }

    /** Also for a connection that does not exist: what is wrong with the input is said first. */
    @Test
    void updateChecksTheSettingsBeforeItLooksForTheConnection() {
        assertRefused(
                () -> service.update(UUID.randomUUID(), settings(null, "{}", null, true)),
                "filterRules",
                "Filter rules must be a JSON list of rules");
    }

    @Test
    void deleteRemovesTheConnection() {
        Connection created = create(settings(null, null, null, true));

        assertThat(service.delete(created.getId())).isTrue();
        assertThat(service.find(created.getId())).isEmpty();
        assertThat(service.delete(created.getId())).isFalse();
        assertThat(service.delete(null)).isFalse();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "8f0e1c5a-3b1d-4c56-9a44-2f6d7b8c9d10")
    void findOfAConnectionThatDoesNotExistIsEmpty(UUID id) {
        assertThat(service.find(id)).isEmpty();
    }

    @Test
    void listsAllConnectionsAndThoseOfOneSource() {
        Source orders = data.source("orders");
        Source invoices = data.source("invoices");
        Destination destination = data.destination();
        Connection first =
                service.create(
                        orders.getId(), destination.getId(), settings("1", null, null, true));
        Connection second =
                service.create(
                        invoices.getId(), destination.getId(), settings("2", null, null, false));
        Connection third =
                service.create(
                        orders.getId(), destination.getId(), settings("3", null, null, false));

        entityManager.clear();
        assertThat(service.list())
                .extracting(Connection::getId)
                .containsExactly(first.getId(), second.getId(), third.getId());
        assertThat(service.listForSource(orders.getId()))
                .extracting(Connection::getId)
                .containsExactly(first.getId(), third.getId());
        assertThat(service.listForSource(invoices.getId()))
                .extracting(Connection::getId)
                .containsExactly(second.getId());
        assertThat(service.listForSource(UUID.randomUUID())).isEmpty();
    }

    private Connection create(ConnectionSettings settings) {
        return service.create(
                data.source("orders-" + shortId()).getId(), data.destination().getId(), settings);
    }

    private ConnectionSettings settings(String name, String rules, String policy, boolean enabled) {
        return new ConnectionSettings(name, json(rules), json(policy), enabled);
    }

    private JsonNode json(String text) {
        return text == null ? null : data.json(text);
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private boolean filterRulesColumnIsNull(Connection connection) {
        return jdbc.sql("SELECT filter_rules IS NULL FROM connections WHERE id = ?")
                .param(connection.getId())
                .query(Boolean.class)
                .single();
    }

    /** Reads the connection from the database again, and not from what the test already holds. */
    private Connection reload(UUID id) {
        entityManager.flush();
        entityManager.clear();
        return connections.findById(id).orElseThrow();
    }

    /** Moves the row's timestamps into the past, so a later change of updated_at shows. */
    private void backdate(UUID id) {
        jdbc.sql(
                        """
                        UPDATE connections
                        SET created_at = created_at - interval '1 hour',
                            updated_at = updated_at - interval '1 hour'
                        WHERE id = ?
                        """)
                .param(id)
                .update();
    }

    private static void assertRefused(ThrowingCallable action, String field, String message) {
        assertThatThrownBy(action)
                .isInstanceOfSatisfying(
                        InvalidInputException.class, e -> assertThat(e.field()).isEqualTo(field))
                .hasMessageStartingWith(message);
    }
}
