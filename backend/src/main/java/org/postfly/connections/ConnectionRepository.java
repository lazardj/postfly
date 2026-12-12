package org.postfly.connections;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.postfly.common.Columns;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class ConnectionRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    ConnectionRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * @throws org.springframework.dao.DataIntegrityViolationException if the source or the
     *     destination does not exist
     */
    public Connection insert(NewConnection connection) {
        return jdbc.sql(
                        """
                        INSERT INTO connections
                          (source_id, destination_id, name, filter_rules, retry_policy, enabled)
                        VALUES
                          (:sourceId, :destinationId, :name, CAST(:filterRules AS jsonb),
                           CAST(:retryPolicy AS jsonb), :enabled)
                        RETURNING *
                        """)
                .param("sourceId", connection.sourceId())
                .param("destinationId", connection.destinationId())
                .param("name", connection.name())
                .param("filterRules", Columns.jsonb(connection.filterRules()))
                .param("retryPolicy", Columns.jsonb(connection.retryPolicy()))
                .param("enabled", connection.enabled())
                .query(this::map)
                .single();
    }

    public Optional<Connection> findById(UUID id) {
        return jdbc.sql("SELECT * FROM connections WHERE id = :id")
                .param("id", id)
                .query(this::map)
                .optional();
    }

    /** All connections, oldest first. */
    public List<Connection> findAll() {
        return jdbc.sql("SELECT * FROM connections ORDER BY id").query(this::map).list();
    }

    /** The connections of one source, enabled or not, oldest first. */
    public List<Connection> findBySourceId(UUID sourceId) {
        return jdbc.sql("SELECT * FROM connections WHERE source_id = :sourceId ORDER BY id")
                .param("sourceId", sourceId)
                .query(this::map)
                .list();
    }

    /**
     * The enabled connections of a source, oldest first, for creating deliveries through them.
     *
     * <p>Until the calling transaction ends, none of them can be deleted: a deletion waits. So a
     * delivery created for one of them in that transaction cannot fail because the connection has
     * just gone. Changes to a connection's settings are not held up.
     */
    public List<Connection> lockEnabledBySourceId(UUID sourceId) {
        return jdbc.sql(
                        """
                        SELECT * FROM connections
                        WHERE source_id = :sourceId AND enabled
                        ORDER BY id
                        FOR KEY SHARE
                        """)
                .param("sourceId", sourceId)
                .query(this::map)
                .list();
    }

    /**
     * Saves every field that can change and sets {@code updated_at}. A connection keeps its source
     * and destination for life, so those two are not saved.
     *
     * @return the saved connection, or empty if it no longer exists
     */
    public Optional<Connection> update(Connection connection) {
        return jdbc.sql(
                        """
                        UPDATE connections
                        SET name = :name,
                            filter_rules = CAST(:filterRules AS jsonb),
                            retry_policy = CAST(:retryPolicy AS jsonb),
                            enabled = :enabled,
                            updated_at = now()
                        WHERE id = :id
                        RETURNING *
                        """)
                .param("id", connection.id())
                .param("name", connection.name())
                .param("filterRules", Columns.jsonb(connection.filterRules()))
                .param("retryPolicy", Columns.jsonb(connection.retryPolicy()))
                .param("enabled", connection.enabled())
                .query(this::map)
                .optional();
    }

    /**
     * Deletes the connection with its deliveries. The events stay.
     *
     * @return whether the connection existed
     */
    public boolean delete(UUID id) {
        return jdbc.sql("DELETE FROM connections WHERE id = :id").param("id", id).update() > 0;
    }

    private Connection map(ResultSet rs, int rowNum) throws SQLException {
        return new Connection(
                Columns.uuid(rs, "id"),
                Columns.uuid(rs, "source_id"),
                Columns.uuid(rs, "destination_id"),
                rs.getString("name"),
                Columns.json(rs, "filter_rules", json),
                Columns.json(rs, "retry_policy", json),
                rs.getBoolean("enabled"),
                Columns.instant(rs, "created_at"),
                Columns.instant(rs, "updated_at"));
    }
}
