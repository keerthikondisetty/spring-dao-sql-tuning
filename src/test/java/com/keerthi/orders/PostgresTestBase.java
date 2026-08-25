package com.keerthi.orders;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * A real Postgres for the tests, obtained one of two ways.
 *
 * By default the suite starts one with Testcontainers, which is what happens
 * on a developer machine and in CI. If TEST_DATABASE_URL is set it uses that
 * instead and starts nothing.
 *
 * The second mode is not a convenience. Testcontainers has to reach the Docker
 * daemon, and there are real environments where it cannot: Docker Desktop 29
 * answers /info with HTTP 400 when the call comes from inside a container, so
 * running the build in a Maven container fails with "Could not find a valid
 * Docker environment" even though Docker is working perfectly. Pointing the
 * suite at a database that already exists sidesteps the whole question, and it
 * is also how you would run these tests against a shared instance.
 *
 * What is deliberately *not* here is H2. Its Postgres compatibility mode
 * accepts SQL that Postgres rejects, handles TIMESTAMPTZ differently, and has
 * no idea what BIGSERIAL is. Every one of those differences surfaces for the
 * first time in production.
 */
@SpringBootTest
public abstract class PostgresTestBase {

    private static final String EXTERNAL_URL = System.getenv("TEST_DATABASE_URL");

    private static PostgreSQLContainer<?> postgres;

    static {
        if (EXTERNAL_URL == null || EXTERNAL_URL.isBlank()) {
            postgres = new PostgreSQLContainer<>("postgres:17-alpine")
                    .withDatabaseName("orders")
                    .withUsername("orders")
                    .withPassword("orders");
            postgres.start();
        }
    }

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        if (postgres != null) {
            registry.add("spring.datasource.url", postgres::getJdbcUrl);
            registry.add("spring.datasource.username", postgres::getUsername);
            registry.add("spring.datasource.password", postgres::getPassword);
        } else {
            registry.add("spring.datasource.url", () -> EXTERNAL_URL);
            registry.add("spring.datasource.username",
                    () -> envOrDefault("TEST_DATABASE_USER", "orders"));
            registry.add("spring.datasource.password",
                    () -> envOrDefault("TEST_DATABASE_PASSWORD", "orders"));
        }
    }

    private static String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? fallback : value;
    }
}
