package org.postfly;

import org.springframework.boot.SpringApplication;

/**
 * Runs Postfly against a throwaway PostgreSQL container, with no database to set up: {@code ./mvnw
 * spring-boot:test-run}. Data is gone when it stops.
 */
public class TestPostflyApplication {

    public static void main(String[] args) {
        SpringApplication.from(PostflyApplication::main)
                .with(TestcontainersConfiguration.class)
                .run(args);
    }
}
