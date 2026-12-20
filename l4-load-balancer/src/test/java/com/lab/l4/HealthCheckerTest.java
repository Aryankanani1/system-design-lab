package com.lab.l4;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.List;
import org.junit.jupiter.api.Test;

// Calls checkAll() directly instead of waiting for the schedule, so the tests are fast and deterministic.
class HealthCheckerTest {

    @Test
    void backendWithAListenerStaysHealthy() throws IOException {
        try (var server = new ServerSocket(0)) {               // port 0 = any free port
            var backend = new Backend("localhost", server.getLocalPort());

            new HealthChecker(List.of(backend)).checkAll();

            assertThat(backend.isHealthy()).isTrue();
        }
    }

    @Test
    void backendIsMarkedDownWhenNothingListensAndUpWhenItReturns() throws IOException {
        int port;
        try (var probe = new ServerSocket(0)) {
            port = probe.getLocalPort();                       // grab a free port, then release it
        }
        var backend = new Backend("localhost", port);
        var checker = new HealthChecker(List.of(backend));

        checker.checkAll();
        assertThat(backend.isHealthy()).isFalse();

        try (var server = new ServerSocket(port)) {
            checker.checkAll();
            assertThat(backend.isHealthy()).isTrue();
        }
    }

    @Test
    void oneBadBackendDoesNotStopTheOthersBeingChecked() throws IOException {
        try (var server = new ServerSocket(0)) {
            var invalid = new Backend("localhost", -1);        // InetSocketAddress throws IllegalArgumentException
            var good = new Backend("localhost", server.getLocalPort());
            good.setHealthy(false);

            new HealthChecker(List.of(invalid, good)).checkAll();

            assertThat(good.isHealthy()).isTrue();
        }
    }
}
