package com.lab.l7.upstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import com.lab.l7.FakeBackend;
import com.lab.l7.FakeBackend.Mode;
import com.lab.l7.http.HttpHeaders;
import com.lab.l7.http.HttpRequest;
import com.lab.l7.http.HttpResponse;
import org.junit.jupiter.api.Test;

class BackendClientTest {

    static HttpRequest get() {
        return request("GET");
    }

    static HttpRequest request(String method) {
        var headers = new HttpHeaders();
        headers.add("Host", "backend");
        return new HttpRequest(method, "/hello", "HTTP/1.1", headers, new byte[0]);
    }

    @Test
    void returnsTheBackendsResponse() throws IOException {
        try (var fake = new FakeBackend("A")) {
            HttpResponse r = new BackendClient(2_000).send(fake.backend(), get());

            assertThat(r.status()).isEqualTo(200);
            assertThat(new String(r.body(), StandardCharsets.UTF_8).strip()).isEqualTo("A");
            assertThat(fake.received.getFirst().target()).isEqualTo("/hello");
        }
    }

    @Test
    void refusedConnectIsUnreachableSoItMayBeRetried() throws IOException {
        int deadPort;
        try (var s = new ServerSocket(0)) {
            deadPort = s.getLocalPort();
        }

        assertThatThrownBy(() -> new BackendClient(2_000).send(new Backend("localhost", deadPort), get()))
                .isInstanceOf(BackendClient.Unreachable.class);
    }

    @Test
    void slowBackendIsATimeoutNotUnreachableSoItIsNeverRetried() throws IOException {
        // The kernel completes the TCP handshake from the listen backlog, so the connect succeeds
        // even though nobody ever calls accept() or answers.
        try (var silent = new ServerSocket(0)) {
            assertThatThrownBy(() -> new BackendClient(200).send(new Backend("localhost", silent.getLocalPort()), get()))
                    .isInstanceOf(SocketTimeoutException.class)
                    .isNotInstanceOf(BackendClient.Unreachable.class);
        }
    }

    // --- connection pooling ---

    @Test
    void keepAliveConnectionsAreReused() throws IOException {
        try (var fake = new FakeBackend("A", Mode.KEEP_ALIVE)) {
            var client = new BackendClient(2_000);

            for (int i = 0; i < 10; i++) {
                assertThat(client.send(fake.backend(), get()).status()).isEqualTo(200);
            }

            assertThat(fake.connections.get()).isEqualTo(1);          // one handshake for ten requests
        }
    }

    @Test
    void aConnectionTheBackendSaidToCloseIsNotReused() throws IOException {
        try (var fake = new FakeBackend("A", Mode.CLOSE)) {
            var client = new BackendClient(2_000);

            for (int i = 0; i < 3; i++) {
                client.send(fake.backend(), get());
            }

            assertThat(fake.connections.get()).isEqualTo(3);
        }
    }

    @Test
    void aStaleConnectionIsRetriedOnceOnAFreshOneForAGet() throws IOException {
        try (var fake = new FakeBackend("A", Mode.CLOSE_SILENTLY)) {
            var client = new BackendClient(2_000);
            client.send(fake.backend(), get());                       // pooled, but the fake has closed it

            HttpResponse r = client.send(fake.backend(), get());

            assertThat(r.status()).isEqualTo(200);
            assertThat(fake.connections.get()).isEqualTo(2);
            assertThat(fake.received).hasSize(2);                     // the stale attempt never arrived
        }
    }

    @Test
    void aStaleConnectionIsNotRetriedForAPostBecauseItMightRunTwice() throws IOException {
        try (var fake = new FakeBackend("A", Mode.CLOSE_SILENTLY)) {
            var client = new BackendClient(2_000);
            client.send(fake.backend(), get());

            assertThatThrownBy(() -> client.send(fake.backend(), request("POST")))
                    .isInstanceOf(IOException.class)
                    .isNotInstanceOf(BackendClient.Unreachable.class);   // not "safe to try elsewhere" either
            assertThat(fake.received).hasSize(1);
        }
    }

    @Test
    void connectionsIdleForLongerThanTheTimeoutAreNotReused() throws IOException {
        AtomicLong now = new AtomicLong();
        var client = new BackendClient(2_000, new ConnectionPool(32, Duration.ofSeconds(30), now::get));
        try (var fake = new FakeBackend("A", Mode.KEEP_ALIVE)) {
            client.send(fake.backend(), get());
            now.addAndGet(Duration.ofSeconds(30).toNanos());          // Tomcat would close it at 60 s

            client.send(fake.backend(), get());

            assertThat(fake.connections.get()).isEqualTo(2);
        }
    }
}
