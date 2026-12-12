package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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

    @Autowired private SourceRepository sources;

    @Autowired private DestinationRepository destinations;

    @Autowired private TestData data;

    @Autowired private JdbcClient jdbc;

    @Test
    void createsAConnectionWithTheDefaults() {
        Source source = data.source("orders");
        Destination destination = data.destination();

        Connection created =
                service.create(
                        source.getId(), destination.getId(), settings(null, null, null, true));

        assertThat(created.sourceId()).isEqualTo(source.getId());
        assertThat(created.destinationId()).isEqualTo(destination.getId());
        assertThat(created.name()).isNull();
        assertThat(created.filterRules()).isNull();
        assertThat(created.retryPolicy()).isEqualTo(RetryPolicy.DEFAULT.toJson());
        assertThat(created.enabled()).isTrue();
        assertThat(connections.findById(created.id())).contains(created);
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

        assertThat(created.name()).isEqualTo("Paid invoices");
        assertThat(created.filterRules()).isEqualTo(data.json(RULES));
        assertThat(created.retryPolicy()).isEqualTo(data.json(policy));
        assertThat(created.enabled()).isFalse();
    }

    /** The stored policy shows what applies, also where the default was taken. */
    @Test
    void storesTheRetryPolicyWithEveryFieldWrittenOut() {
        Connection created = create(settings(null, null, "{\"maxAttempts\": 3}", true));

        assertThat(created.retryPolicy())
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

        assertThat(created.filterRules()).isNull();
        assertThat(filterRulesColumnIsNull(created)).isTrue();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            ignoreLeadingAndTrailingWhitespace = false,
            value = {"  Orders to billing  |Orders to billing", "x|x", "   |", "|"})
    void storesTheNameWithoutSpacesAroundIt(String given, String stored) {
        Connection created = create(settings(given, null, null, true));

        assertThat(created.name()).isEqualTo(stored);
    }

    @Test
    void nameCanBe200CharactersLong() {
        assertThat(create(settings("n".repeat(200), null, null, true)).name()).hasSize(200);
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

        assertThat(service.listForSource(source.getId())).containsExactly(first, second);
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
        sources.deleteById(gone.getId());
        // Written at once: the code under test reads with SQL and would not see it otherwise.
        sources.flush();
        SourceRepository claimsItExists = mock(SourceRepository.class);
        when(claimsItExists.findById(any())).thenReturn(Optional.of(gone));
        ConnectionService racing = new ConnectionService(connections, claimsItExists, destinations);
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
        Connection created = create(settings("Old", null, null, true));
        backdate(created);

        Optional<Connection> updated =
                service.update(
                        created.id(), settings(" New ", RULES, "{\"maxAttempts\": 2}", false));

        assertThat(updated).isPresent();
        Connection connection = updated.get();
        assertThat(connection.id()).isEqualTo(created.id());
        assertThat(connection.sourceId()).isEqualTo(created.sourceId());
        assertThat(connection.destinationId()).isEqualTo(created.destinationId());
        assertThat(connection.name()).isEqualTo("New");
        assertThat(connection.filterRules()).isEqualTo(data.json(RULES));
        assertThat(connection.retryPolicy().get("maxAttempts").intValue()).isEqualTo(2);
        assertThat(connection.retryPolicy().get("jitter").doubleValue()).isEqualTo(0.2);
        assertThat(connection.enabled()).isFalse();
        assertThat(connection.createdAt())
                .isEqualTo(created.createdAt().minus(1, ChronoUnit.HOURS));
        assertThat(connection.updatedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(service.find(created.id())).contains(connection);
    }

    @Test
    void updateCanTakeTheFilterRulesAwayAndGoBackToTheDefaultPolicy() {
        Connection created = create(settings("Paid", RULES, "{\"maxAttempts\": 2}", true));

        Connection updated =
                service.update(created.id(), settings(null, null, null, true)).orElseThrow();

        assertThat(updated.name()).isNull();
        assertThat(updated.filterRules()).isNull();
        assertThat(filterRulesColumnIsNull(updated)).isTrue();
        assertThat(updated.retryPolicy()).isEqualTo(RetryPolicy.DEFAULT.toJson());
    }

    @Test
    void updateOfAConnectionThatDoesNotExistChangesNothing() {
        create(settings("Kept", null, null, true));

        assertThat(service.update(UUID.randomUUID(), settings("Other", null, null, false)))
                .isEmpty();
        assertThat(service.list()).extracting(Connection::name).containsExactly("Kept");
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
        Connection created = create(settings("Kept", RULES, "{\"maxAttempts\": 2}", true));

        assertRefused(
                () -> service.update(created.id(), settings("Changed", rules, policy, false)),
                field,
                "");
        assertThat(service.find(created.id())).contains(created);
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

        assertThat(service.delete(created.id())).isTrue();
        assertThat(service.find(created.id())).isEmpty();
        assertThat(service.delete(created.id())).isFalse();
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

        assertThat(service.list()).containsExactly(first, second, third);
        assertThat(service.listForSource(orders.getId())).containsExactly(first, third);
        assertThat(service.listForSource(invoices.getId())).containsExactly(second);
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
                .param(connection.id())
                .query(Boolean.class)
                .single();
    }

    /** now() does not move inside a transaction, so the row is made older to see a change. */
    private void backdate(Connection connection) {
        jdbc.sql(
                        """
                        UPDATE connections
                        SET created_at = created_at - interval '1 hour',
                            updated_at = updated_at - interval '1 hour'
                        WHERE id = ?
                        """)
                .param(connection.id())
                .update();
    }

    private static void assertRefused(ThrowingCallable action, String field, String message) {
        assertThatThrownBy(action)
                .isInstanceOfSatisfying(
                        InvalidInputException.class, e -> assertThat(e.field()).isEqualTo(field))
                .hasMessageStartingWith(message);
    }
}
