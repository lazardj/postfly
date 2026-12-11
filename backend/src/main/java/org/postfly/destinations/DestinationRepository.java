package org.postfly.destinations;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.postfly.common.Columns;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class DestinationRepository {

    private final JdbcClient jdbc;

    DestinationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Destination insert(NewDestination destination) {
        return jdbc.sql(
                        """
                        INSERT INTO destinations
                          (name, url, headers_enc, signing_secret_enc, timeout_ms,
                           max_concurrency, paused)
                        VALUES
                          (:name, :url, :headers, :signingSecret, :timeoutMs, :maxConcurrency,
                           :paused)
                        RETURNING *
                        """)
                .param("name", destination.name())
                .param("url", destination.url())
                .param("headers", Columns.bytea(destination.headers()))
                .param("signingSecret", Columns.bytea(destination.signingSecret()))
                .param("timeoutMs", destination.timeoutMs())
                .param("maxConcurrency", destination.maxConcurrency())
                .param("paused", destination.paused())
                .query(DestinationRepository::map)
                .single();
    }

    public Optional<Destination> findById(UUID id) {
        return jdbc.sql("SELECT * FROM destinations WHERE id = :id")
                .param("id", id)
                .query(DestinationRepository::map)
                .optional();
    }

    /** All destinations, oldest first. */
    public List<Destination> findAll() {
        return jdbc.sql("SELECT * FROM destinations ORDER BY id")
                .query(DestinationRepository::map)
                .list();
    }

    /**
     * Saves every field that can change and sets {@code updated_at}.
     *
     * @return the saved destination, or empty if it no longer exists
     */
    public Optional<Destination> update(Destination destination) {
        return jdbc.sql(
                        """
                        UPDATE destinations
                        SET name = :name,
                            url = :url,
                            headers_enc = :headers,
                            signing_secret_enc = :signingSecret,
                            timeout_ms = :timeoutMs,
                            max_concurrency = :maxConcurrency,
                            paused = :paused,
                            updated_at = now()
                        WHERE id = :id
                        RETURNING *
                        """)
                .param("id", destination.id())
                .param("name", destination.name())
                .param("url", destination.url())
                .param("headers", Columns.bytea(destination.headers()))
                .param("signingSecret", Columns.bytea(destination.signingSecret()))
                .param("timeoutMs", destination.timeoutMs())
                .param("maxConcurrency", destination.maxConcurrency())
                .param("paused", destination.paused())
                .query(DestinationRepository::map)
                .optional();
    }

    /**
     * @return whether the destination existed
     * @throws org.springframework.dao.DataIntegrityViolationException if a connection still uses
     *     the destination
     */
    public boolean delete(UUID id) {
        return jdbc.sql("DELETE FROM destinations WHERE id = :id").param("id", id).update() > 0;
    }

    private static Destination map(ResultSet rs, int rowNum) throws SQLException {
        return new Destination(
                Columns.uuid(rs, "id"),
                rs.getString("name"),
                rs.getString("url"),
                Columns.encrypted(rs, "headers_enc"),
                Columns.encrypted(rs, "signing_secret_enc"),
                rs.getInt("timeout_ms"),
                rs.getInt("max_concurrency"),
                rs.getBoolean("paused"),
                Columns.instant(rs, "created_at"),
                Columns.instant(rs, "updated_at"));
    }
}
