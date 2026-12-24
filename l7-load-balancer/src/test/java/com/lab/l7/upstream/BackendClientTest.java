package com.lab.l7.upstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import com.lab.l7.FakeBackend;
import com.lab.l7.http.HttpHeaders;
import com.lab.l7.http.HttpRequest;
import com.lab.l7.http.HttpResponse;
import org.junit.jupiter.api.Test;

class BackendClientTest {

    static HttpRequest get() {
        var headers = new HttpHeaders();
        headers.add("Host", "backend");
        headers.add("Connection", "close");
        return new HttpRequest("GET", "/hello", "HTTP/1.1", headers, new byte[0]);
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
}
