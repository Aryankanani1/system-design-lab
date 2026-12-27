package com.lab.backend;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * A real Postgres in Docker, started once and shared by every test that imports this. @ServiceConnection
 * points spring.datasource at it. It runs the same schema as docker compose, without the 1M-row seed.
 */
@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfig {

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgres() {
        return new PostgreSQLContainer<>(DockerImageName.parse("postgres:18"))
                .withCopyFileToContainer(MountableFile.forHostPath("../db/init/01-schema.sql"),
                        "/docker-entrypoint-initdb.d/01-schema.sql");
    }
}
