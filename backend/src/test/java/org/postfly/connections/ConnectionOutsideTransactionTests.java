package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.destinations.Destination;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * What {@link ConnectionService} does for callers that have no transaction of their own, as the
 * HTTP API will call it. The source and the destination of a connection are not loaded for them,
 * but their ids must be there all the same. These tests run without a transaction as well, so they
 * commit their rows and clean up afterwards.
 */
@IntegrationTest
class ConnectionOutsideTransactionTests {

    @Autowired private ConnectionService service;

    @Autowired private TestData data;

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
        Connection created = service.create(source.getId(), destination.getId(), settings("New"));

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

        Connection changed = service.update(id, settings("Changed")).orElseThrow();

        assertThat(changed.getName()).isEqualTo("Changed");
        assertCarriesTheIds(changed);
    }

    @Test
    void listedConnectionsCarryTheIdsOfTheirSourceAndDestination() {
        data.connection(source, destination);
        data.connection(source, destination);

        List<Connection> all = service.list();
        List<Connection> ofSource = service.listForSource(source.getId());

        assertThat(all).hasSize(2).allSatisfy(this::assertCarriesTheIds);
        assertThat(ofSource).hasSize(2).allSatisfy(this::assertCarriesTheIds);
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

    private static ConnectionSettings settings(String name) {
        return new ConnectionSettings(name, null, null, true);
    }
}
