package dev.meteredbilling;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A real PostgreSQL 17. Never H2: the invariants under test are deferred constraint triggers,
 * exclusion constraints, row locks and {@code SKIP LOCKED}, none of which an in-memory
 * database reproduces.
 *
 * <p>The image defaults to {@code postgres:17-alpine}. Where Docker Hub is unreachable or rate
 * limited, point it at a mirror without touching the code:
 * {@code ./mvnw verify -Dpostgres.image=mirror.gcr.io/library/postgres:17-alpine}
 * (or the {@code POSTGRES_IMAGE} environment variable).
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    static final DockerImageName POSTGRES = DockerImageName
            .parse(System.getProperty("postgres.image",
                    System.getenv().getOrDefault("POSTGRES_IMAGE", "postgres:17-alpine")))
            .asCompatibleSubstituteFor("postgres");

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer(POSTGRES)
                .withDatabaseName("billing")
                .withUsername("billing")
                .withPassword("billing");
    }
}
