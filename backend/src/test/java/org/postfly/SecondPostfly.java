package org.postfly;

import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;

/** For tests that start a second Postfly next to the one that all tests share. */
public final class SecondPostfly {

    private SecondPostfly() {}

    /**
     * The settings of a Postfly on the database of the tests, which sends nothing and picks its
     * port. A test adds the settings it is about and starts {@link PostflyApplication} with them.
     */
    public static Map<String, Object> settings(JdbcConnectionDetails database) {
        Map<String, Object> settings = new HashMap<>();
        // By the names of the environment: application.yml wins over other names here.
        settings.put("POSTFLY_DATABASE_URL", database.getJdbcUrl());
        settings.put("POSTFLY_DATABASE_USERNAME", database.getUsername());
        settings.put("POSTFLY_DATABASE_PASSWORD", database.getPassword());
        settings.put("POSTFLY_WORKER_ENABLED", "false");
        settings.put("spring.web.resources.static-locations", "classpath:/ui-fixture/");
        settings.put("server.port", "0");
        return settings;
    }
}
