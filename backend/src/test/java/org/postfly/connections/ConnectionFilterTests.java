package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.Header;
import org.postfly.connections.filter.FilterSubject;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

/**
 * Whether an event goes through a connection. The rules themselves have their tests with {@link
 * org.postfly.connections.filter.FilterRules}: here is what is made of a connection's rules.
 */
@ExtendWith(OutputCaptureExtension.class)
class ConnectionFilterTests {

    private static final UUID ID = UUID.fromString("0193a6b2-7c1e-7000-8000-0000000000c1");

    private final JsonMapper json = JsonMapper.shared();

    @Test
    void connectionWithoutRulesLetsEveryEventThrough() {
        assertThat(ConnectionFilter.matches(connection(null), subject("{\"type\": \"a\"}")))
                .isTrue();
        assertThat(ConnectionFilter.matches(connection("null"), subject("not JSON"))).isTrue();
        assertThat(ConnectionFilter.matches(connection("[]"), subject(""))).isTrue();
    }

    @Test
    void eventGoesThroughWhenEveryRuleOfTheConnectionMatches(CapturedOutput output) {
        Connection connection =
                connection(
                        """
                        [{"path": "$.type", "op": "eq", "value": "order.paid"},
                         {"header": "x-topic", "op": "eq", "value": "orders"}]
                        """);

        assertThat(ConnectionFilter.matches(connection, subject("{\"type\": \"order.paid\"}")))
                .isTrue();
        assertThat(ConnectionFilter.matches(connection, subject("{\"type\": \"order.made\"}")))
                .isFalse();
        assertThat(
                        ConnectionFilter.matches(
                                connection,
                                new FilterSubject(
                                        List.of(new Header("X-Topic", "refunds")),
                                        bytes("{\"type\": \"order.paid\"}"))))
                .isFalse();
        assertThat(output.getOut())
                .as("rules that keep an event out are no fault")
                .doesNotContain("filter rules that cannot be used");
    }

    /**
     * Rules are checked when a connection is saved. Rules that got into the database some other way
     * let nothing through: sending everything could deliver what they were meant to keep out.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "[{\"path\": \"$.type\", \"op\": \"sounds-like\", \"value\": \"a\"}]",
                "{\"path\": \"$.type\", \"op\": \"eq\", \"value\": \"order.paid\"}",
                "\"everything\"",
                "[{}]"
            })
    void connectionWhoseRulesCannotBeUsedLetsNothingThroughAndSaysSo(
            String rules, CapturedOutput output) {
        boolean through =
                ConnectionFilter.matches(
                        connection(rules),
                        subject("{\"type\": \"order.paid\", \"card\": \"4242\"}"));

        assertThat(through).isFalse();
        assertThat(output.getOut())
                .contains("WARN")
                .contains("Connection " + ID + " has filter rules that cannot be used")
                .contains("so its deliveries are filtered")
                .doesNotContain("4242");
    }

    private Connection connection(String rules) {
        Connection connection = mock(Connection.class);
        when(connection.getId()).thenReturn(ID);
        when(connection.getFilterRules()).thenReturn(rules == null ? null : json.readTree(rules));
        return connection;
    }

    private static FilterSubject subject(String body) {
        return new FilterSubject(List.of(new Header("X-Topic", "orders")), bytes(body));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
