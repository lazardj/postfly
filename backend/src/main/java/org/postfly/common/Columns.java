package org.postfly.common;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.postfly.crypto.EncryptedValue;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Conversions between Java values and the PostgreSQL column types the repositories use. Every
 * method passes {@code null} through, for nullable columns.
 */
public final class Columns {

    private Columns() {}

    public static UUID uuid(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, UUID.class);
    }

    /** Reads a {@code timestamptz} column. */
    public static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    /** The parameter value for a {@code timestamptz} column. The driver does not take Instant. */
    public static OffsetDateTime timestamptz(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    /** Reads a nullable {@code int} column. */
    public static Integer integer(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, Integer.class);
    }

    /** Reads a {@code bytea} column that holds an encrypted value. */
    public static EncryptedValue encrypted(ResultSet rs, String column) throws SQLException {
        byte[] bytes = rs.getBytes(column);
        return bytes == null ? null : new EncryptedValue(bytes);
    }

    /** The parameter value for a {@code bytea} column that holds an encrypted value. */
    public static byte[] bytea(EncryptedValue value) {
        return value == null ? null : value.bytes();
    }

    /** Reads a {@code jsonb} column. */
    public static JsonNode json(ResultSet rs, String column, JsonMapper mapper)
            throws SQLException {
        String value = rs.getString(column);
        return value == null ? null : mapper.readTree(value);
    }

    /**
     * The parameter value for a {@code jsonb} column, to use as {@code CAST(:name AS jsonb)}. A
     * JSON {@code null} is stored as SQL {@code NULL}.
     */
    public static String jsonb(JsonNode node) {
        return node == null || node.isNull() ? null : node.toString();
    }
}
