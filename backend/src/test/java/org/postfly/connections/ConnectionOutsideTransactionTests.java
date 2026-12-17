package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.common.JsonFields;
import org.postfly.destinations.Destination;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

/**
 * What {@link ConnectionService} does for callers that have no transaction of their own, as the
 * HTTP API calls it. The source and the destination of a connection are not loaded for them, but
 * their ids must be there all the same. These tests run without a transaction as well, so they
 * commit their rows and clean up afterwards.
 */
@IntegrationTest
class ConnectionOutsideTransactionTests {

    @Autowired private ConnectionService service;

    @Autowired private TestData data;

    @Autowired private JsonMapper json;

    private Source source;
    private Destination destination;

    @BeforeEach
    void createSourceAndDestination() {
        source = data.source("orders");
        destination = data.destination();
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    @Test
    void createdConnectionCarriesItsSourceAndDestination() {
        Connection created =
                service.create(
                        JsonFields.of(
                                json.readTree(
                                        ConnectionApi.between(
                                                source.getId(),
                                                destination.getId(),
                                                "\"name\": \"New\"")),
                                ConnectionService.FIELDS_OF_A_NEW_ONE));

        assertThat(created.getName()).isEqualTo("New");
        assertThat(created.getSource().getId()).isEqualTo(source.getId());
        assertThat(created.getSource().getSlug()).isEqualTo("orders");
        assertThat(created.getDestination().getId()).isEqualTo(destination.getId());
        assertThat(created.getDestination().getUrl()).isEqualTo(destination.getUrl());
    }

    @Test
    void foundConnectionCarriesTheIdsOfItsSourceAndDestination() {
        UUID id = data.connection(source, destination).getId();

        assertCarriesTheIds(service.find(id).orElseThrow());
    }

    @Test
    void changedConnectionCarriesTheIdsOfItsSourceAndDestination() {
        UUID id = data.connection(source, destination).getId();

        Connection changed =
                service.update(
                                id,
                                JsonFields.of(
                                        json.readTree("{\"name\": \"Changed\"}"),
                                        ConnectionService.FIELDS_OF_A_CHANGE))
                        .orElseThrow();

        assertThat(changed.getName()).isEqualTo("Changed");
        assertCarriesTheIds(changed);
    }

    @Test
    void listedConnectionsCarryTheIdsOfTheirSourceAndDestination() {
        data.connection(source, destination);
        data.connection(source, destination);

        List<Connection> all = service.list(null, null);
        List<Connection> ofSource = service.list(source.getId(), null);
        List<Connection> toDestination = service.list(null, destination.getId());
        List<Connection> between = service.list(source.getId(), destination.getId());

        assertThat(all).hasSize(2).allSatisfy(this::assertCarriesTheIds);
        assertThat(ofSource).hasSize(2).allSatisfy(this::assertCarriesTheIds);
        assertThat(toDestination).hasSize(2).allSatisfy(this::assertCarriesTheIds);
        assertThat(between).hasSize(2).allSatisfy(this::assertCarriesTheIds);
    }

    @Test
    void connectionIsDeletedWithoutATransactionOfTheCaller() {
        UUID id = data.connection(source, destination).getId();

        assertThat(service.delete(id)).isTrue();
        assertThat(service.find(id)).isEmpty();
        assertThat(service.delete(id)).isFalse();
    }

    private void assertCarriesTheIds(Connection connection) {
        assertThat(connection.getSource().getId()).isEqualTo(source.getId());
        assertThat(connection.getDestination().getId()).isEqualTo(destination.getId());
    }
}
