package org.postfly.delivery;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.postfly.common.Columns;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class DeliveryAttemptRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    DeliveryAttemptRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public DeliveryAttempt insert(NewDeliveryAttempt attempt) {
        return jdbc.sql(
                        """
                        INSERT INTO delivery_attempts
                          (delivery_id, attempt_number, status_code, duration_ms,
                           response_headers, response_snippet, error)
                        VALUES
                          (:deliveryId, :attemptNumber, :statusCode, :durationMs,
                           CAST(:responseHeaders AS jsonb), :responseSnippet, :error)
                        RETURNING *
                        """)
                .param("deliveryId", attempt.deliveryId())
                .param("attemptNumber", attempt.attemptNumber())
                .param("statusCode", attempt.statusCode())
                .param("durationMs", attempt.durationMs())
                .param("responseHeaders", Columns.headersJsonb(attempt.responseHeaders()))
                .param("responseSnippet", attempt.responseSnippet())
                .param("error", attempt.error())
                .query(this::map)
                .single();
    }

    /** The attempts of one delivery, first attempt first. */
    public List<DeliveryAttempt> findByDeliveryId(UUID deliveryId) {
        return jdbc.sql(
                        """
                        SELECT * FROM delivery_attempts
                        WHERE delivery_id = :deliveryId
                        ORDER BY attempt_number, id
                        """)
                .param("deliveryId", deliveryId)
                .query(this::map)
                .list();
    }

    private DeliveryAttempt map(ResultSet rs, int rowNum) throws SQLException {
        return new DeliveryAttempt(
                Columns.uuid(rs, "id"),
                Columns.uuid(rs, "delivery_id"),
                rs.getInt("attempt_number"),
                Columns.instant(rs, "attempted_at"),
                Columns.integer(rs, "status_code"),
                Columns.integer(rs, "duration_ms"),
                Columns.headers(rs, "response_headers", json),
                rs.getString("response_snippet"),
                rs.getString("error"));
    }
}
