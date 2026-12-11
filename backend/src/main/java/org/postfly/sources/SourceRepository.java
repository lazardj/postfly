package org.postfly.sources;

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
public class SourceRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    SourceRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * @throws org.springframework.dao.DuplicateKeyException if the slug is already taken
     */
    public Source insert(NewSource source) {
        return jdbc.sql(
                        """
                        INSERT INTO sources
                          (slug, name, verifier, verifier_config, secret_enc, dedupe_mode,
                           dedupe_header, enabled)
                        VALUES
                          (:slug, :name, :verifier, CAST(:verifierConfig AS jsonb), :secret,
                           :dedupeMode, :dedupeHeader, :enabled)
                        RETURNING *
                        """)
                .param("slug", source.slug())
                .param("name", source.name())
                .param("verifier", source.verifier())
                .param("verifierConfig", Columns.jsonb(source.verifierConfig()))
                .param("secret", Columns.bytea(source.secret()))
                .param("dedupeMode", source.dedupeMode().dbValue())
                .param("dedupeHeader", source.dedupeHeader())
                .param("enabled", source.enabled())
                .query(this::map)
                .single();
    }

    public Optional<Source> findById(UUID id) {
        return jdbc.sql("SELECT * FROM sources WHERE id = :id")
                .param("id", id)
                .query(this::map)
                .optional();
    }

    public Optional<Source> findBySlug(String slug) {
        return jdbc.sql("SELECT * FROM sources WHERE slug = :slug")
                .param("slug", slug)
                .query(this::map)
                .optional();
    }

    /** All sources, oldest first. */
    public List<Source> findAll() {
        return jdbc.sql("SELECT * FROM sources ORDER BY id").query(this::map).list();
    }

    /**
     * Saves every field that can change and sets {@code updated_at}.
     *
     * @return the saved source, or empty if it no longer exists
     * @throws org.springframework.dao.DuplicateKeyException if the new slug is already taken
     */
    public Optional<Source> update(Source source) {
        return jdbc.sql(
                        """
                        UPDATE sources
                        SET slug = :slug,
                            name = :name,
                            verifier = :verifier,
                            verifier_config = CAST(:verifierConfig AS jsonb),
                            secret_enc = :secret,
                            dedupe_mode = :dedupeMode,
                            dedupe_header = :dedupeHeader,
                            enabled = :enabled,
                            updated_at = now()
                        WHERE id = :id
                        RETURNING *
                        """)
                .param("id", source.id())
                .param("slug", source.slug())
                .param("name", source.name())
                .param("verifier", source.verifier())
                .param("verifierConfig", Columns.jsonb(source.verifierConfig()))
                .param("secret", Columns.bytea(source.secret()))
                .param("dedupeMode", source.dedupeMode().dbValue())
                .param("dedupeHeader", source.dedupeHeader())
                .param("enabled", source.enabled())
                .query(this::map)
                .optional();
    }

    /**
     * Deletes the source with its connections, events and deliveries.
     *
     * @return whether the source existed
     */
    public boolean delete(UUID id) {
        return jdbc.sql("DELETE FROM sources WHERE id = :id").param("id", id).update() > 0;
    }

    private Source map(ResultSet rs, int rowNum) throws SQLException {
        return new Source(
                Columns.uuid(rs, "id"),
                rs.getString("slug"),
                rs.getString("name"),
                rs.getString("verifier"),
                Columns.json(rs, "verifier_config", json),
                Columns.encrypted(rs, "secret_enc"),
                DedupeMode.fromDbValue(rs.getString("dedupe_mode")),
                rs.getString("dedupe_header"),
                rs.getBoolean("enabled"),
                Columns.instant(rs, "created_at"),
                Columns.instant(rs, "updated_at"));
    }
}
