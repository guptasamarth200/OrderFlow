package com.example.trading.auth;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

@Disabled("Enable when running Docker-backed integration tests locally or in CI.")
@Testcontainers
class AuthServiceMySqlIT {
    @Container
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4");

    @Test
    void mysqlContainerStarts() {
        assertThat(mysql.isRunning()).isTrue();
    }
}
