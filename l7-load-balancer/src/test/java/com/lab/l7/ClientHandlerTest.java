package com.lab.l7;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import com.lab.l7.http.HttpHeaders;
import com.lab.l7.http.HttpRequest;
import com.lab.l7.routing.Router;
import com.lab.l7.upstream.Backend;
import com.lab.l7.upstream.BackendClient;
import com.lab.l7.upstream.PassiveHealth;
import org.junit.jupiter.api.Test;

class ClientHandlerTest {

    static HttpRequest get() {
        var headers = new HttpHeaders();
        headers.add("Host", "lb");
        return new HttpRequest("GET", "/hello", "HTTP/1.1", headers, new byte[0]);
    }

    static int deadPort() throws IOException {
        try (var s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    // Regression: each retry used to ask the shared round-robin counter again. Other requests move that
    // counter in between, so a retry could land on the same dead backend and return 502 although a live
    // one was in the pool. Now a request picks once and walks the list, so it always reaches the live one.
    @Test
    void underConcurrentLoadEveryRequestReachesTheLiveBackend() throws IOException {
        try (var live = new FakeBackend("LIVE")) {
            var handler = new ClientHandler(
                    Router.single(List.of(new Backend("localhost", deadPort()), live.backend())),
                    new BackendClient(2_000),
                    NEVER_EJECT);                             // so ejection can't hide the retry bug
            AtomicInteger failures = new AtomicInteger();

            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                for (int t = 0; t < 20; t++) {
                    executor.execute(() -> {
                        for (int i = 0; i < 10; i++) {
                            if (handler.forward(get()).status() != 200) {
                                failures.incrementAndGet();
                            }
                        }
                    });
                }
            }

            assertThat(failures.get()).as("requests that got a 502 despite a live backend").isZero();
        }
    }

    static final PassiveHealth NEVER_EJECT = new PassiveHealth(Integer.MAX_VALUE, Duration.ZERO);

    @Test
    void aDeadBackendIsEjectedAfterThreeFailuresAndRequestsStillSucceed() throws IOException {
        try (var live = new FakeBackend("LIVE")) {
            Backend dead = new Backend("localhost", deadPort());
            var health = new PassiveHealth(3, Duration.ofMinutes(1));
            var handler = new ClientHandler(Router.single(List.of(dead, live.backend())), new BackendClient(2_000), health);

            for (int i = 0; i < 10; i++) {
                assertThat(handler.forward(get()).status()).isEqualTo(200);
            }

            assertThat(health.isAvailable(dead)).isFalse();
            assertThat(health.isAvailable(live.backend())).isTrue();
        }
    }

    @Test
    void aBackendThatAnswers500IsEjectedButItsRepliesStillReachTheClient() throws IOException {
        try (var broken = new FakeBackend("BROKEN"); var good = new FakeBackend("GOOD")) {
            broken.status = 500;                              // up, but failing every request
            var health = new PassiveHealth(3, Duration.ofMinutes(1));
            var handler = new ClientHandler(Router.single(List.of(broken.backend(), good.backend())),
                    new BackendClient(2_000), health);

            List<Integer> statuses = new java.util.ArrayList<>();
            for (int i = 0; i < 10; i++) {
                statuses.add(handler.forward(get()).status());
            }

            assertThat(statuses.subList(0, 6)).containsExactly(500, 200, 500, 200, 500, 200);   // relayed, not retried
            assertThat(statuses.subList(6, 10)).containsOnly(200);                              // ejected after 3
            assertThat(health.isAvailable(broken.backend())).isFalse();
        }
    }
}
