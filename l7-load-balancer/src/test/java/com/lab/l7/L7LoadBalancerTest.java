package com.lab.l7;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class L7LoadBalancerTest {

    // A tiny HTTP server: answers every request with its own name and remembers what it received.
    static final class FakeBackend implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0);
        final String name;
        final List<HttpRequest> received = new CopyOnWriteArrayList<>();
        volatile int delayMs;

        FakeBackend(String name) throws IOException {
            this.name = name;
            Thread.ofVirtual().start(this::serve);
        }

        void serve() {
            while (!server.isClosed()) {
                try (Socket s = server.accept()) {
                    HttpRequest req = HttpParser.parseRequest(new BufferedInputStream(s.getInputStream()));
                    if (req == null) {
                        continue;
                    }
                    received.add(req);
                    Thread.sleep(delayMs);
                    HttpResponse.plain(200, "OK", name).writeTo(s.getOutputStream());   // says Connection: close
                } catch (Exception e) {
                    // closed by the test, or the balancer gave up on us
                }
            }
        }

        Backend backend() {
            return new Backend("localhost", server.getLocalPort());
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    final List<AutoCloseable> toClose = new ArrayList<>();

    @AfterEach
    void closeEverything() throws Exception {
        for (AutoCloseable c : toClose.reversed()) {
            c.close();
        }
    }

    FakeBackend backend(String name) throws IOException {
        var b = new FakeBackend(name);
        toClose.add(b);
        return b;
    }

    // Starts a balancer on a free port and returns a client connected to it.
    Socket balancer(List<Backend> backends, int backendTimeoutMs) throws IOException {
        return balancer(new L7LoadBalancer(backends, backendTimeoutMs));
    }

    Socket balancer(L7LoadBalancer lb) throws IOException {
        var server = new ServerSocket(0);
        Thread.ofVirtual().start(() -> {
            try {
                lb.serve(server);
            } catch (IOException ignored) {
            }
        });
        toClose.add(server);
        var client = new Socket("127.0.0.1", server.getLocalPort());
        client.setSoTimeout(5_000);
        toClose.add(client);
        return client;
    }

    static int deadPort() throws IOException {
        try (var s = new ServerSocket(0)) {
            return s.getLocalPort();                          // free again once closed: connects are refused
        }
    }

    static void send(Socket client, String request) throws IOException {
        OutputStream out = client.getOutputStream();
        out.write(request.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    static String body(HttpResponse r) {
        return new String(r.body(), StandardCharsets.UTF_8).strip();
    }

    static final String GET = "GET /hello HTTP/1.1\r\nHost: lb\r\n\r\n";

    @Test
    void requestsOnOneKeepAliveConnectionAreBalancedPerRequest() throws IOException {
        var a = backend("A");
        var b = backend("B");
        Socket client = balancer(List.of(a.backend(), b.backend()), 2_000);
        InputStream in = new BufferedInputStream(client.getInputStream());

        List<String> servedBy = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            send(client, GET);
            HttpResponse r = HttpParser.parseResponse(in, "GET");
            assertThat(r.header("Connection")).isNull();      // backend's "close" is not passed on
            servedBy.add(body(r));
        }

        assertThat(servedBy).containsExactly("A", "B", "A", "B");   // an L4 balancer would give A, A, A, A
    }

    @Test
    void hopByHopHeadersAreStrippedAndForwardedForIsAppended() throws IOException {
        var a = backend("A");
        Socket client = balancer(List.of(a.backend()), 2_000);

        send(client, "GET /hello HTTP/1.1\r\nHost: lb\r\nConnection: keep-alive, X-Secret\r\nX-Secret: 1\r\n"
                + "Keep-Alive: timeout=5\r\nTE: trailers\r\nUpgrade: websocket\r\nX-Forwarded-For: 10.0.0.1\r\n\r\n");
        HttpParser.parseResponse(new BufferedInputStream(client.getInputStream()), "GET");

        HttpHeaders got = a.received.getFirst().headers();
        assertThat(got.contains("X-Secret")).isFalse();
        assertThat(got.contains("Keep-Alive")).isFalse();
        assertThat(got.contains("TE")).isFalse();
        assertThat(got.contains("Upgrade")).isFalse();
        assertThat(got.get("Connection")).isEqualTo("close");
        assertThat(got.get("X-Forwarded-For")).isEqualTo("10.0.0.1, 127.0.0.1");
        assertThat(got.get("Host")).isEqualTo("lb");
    }

    @Test
    void unreachableBackendIsSkippedWithoutFailingTheRequest() throws IOException {
        var a = backend("A");
        Socket client = balancer(List.of(new Backend("localhost", deadPort()), a.backend()), 2_000);
        InputStream in = new BufferedInputStream(client.getInputStream());

        for (int i = 0; i < 3; i++) {
            send(client, GET);
            HttpResponse r = HttpParser.parseResponse(in, "GET");
            assertThat(r.status()).isEqualTo(200);
            assertThat(body(r)).isEqualTo("A");
        }
    }

    @Test
    void allBackendsDownIs502() throws IOException {
        Socket client = balancer(List.of(new Backend("localhost", deadPort()), new Backend("localhost", deadPort())), 2_000);

        send(client, GET);
        HttpResponse r = HttpParser.parseResponse(new BufferedInputStream(client.getInputStream()), "GET");

        assertThat(r.status()).isEqualTo(502);
    }

    @Test
    void slowBackendIs504() throws IOException {
        var a = backend("A");
        a.delayMs = 1_000;
        Socket client = balancer(List.of(a.backend()), 200);

        send(client, GET);
        HttpResponse r = HttpParser.parseResponse(new BufferedInputStream(client.getInputStream()), "GET");

        assertThat(r.status()).isEqualTo(504);
    }

    @Test
    void malformedRequestGets400AndTheConnectionIsClosed() throws IOException {
        var a = backend("A");
        Socket client = balancer(List.of(a.backend()), 2_000);
        InputStream in = new BufferedInputStream(client.getInputStream());

        send(client, "GET /hello HTTP/1.1\r\n\r\n");          // no Host
        HttpResponse r = HttpParser.parseResponse(in, "GET");

        assertThat(r.status()).isEqualTo(400);
        assertThat(in.read()).isEqualTo(-1);                  // closed: we can't know where the request ended
        assertThat(a.received).isEmpty();
    }

    @Test
    void connectionCloseFromTheClientClosesAfterTheResponse() throws IOException {
        var a = backend("A");
        Socket client = balancer(List.of(a.backend()), 2_000);
        InputStream in = new BufferedInputStream(client.getInputStream());

        send(client, "GET /hello HTTP/1.1\r\nHost: lb\r\nConnection: close\r\n\r\n");
        HttpResponse r = HttpParser.parseResponse(in, "GET");

        assertThat(r.header("Connection")).isEqualTo("close");
        assertThat(in.read()).isEqualTo(-1);
    }

    @Test
    void unsupportedHttpVersionGets505WithItsReasonPhrase() throws IOException {
        var a = backend("A");
        Socket client = balancer(List.of(a.backend()), 2_000);

        send(client, "GET /hello HTTP/2.0\r\nHost: lb\r\n\r\n");
        HttpResponse r = HttpParser.parseResponse(new BufferedInputStream(client.getInputStream()), "GET");

        assertThat(r.status()).isEqualTo(505);
        assertThat(r.reason()).isEqualTo("HTTP Version Not Supported");
        assertThat(a.received).isEmpty();
    }

    // --- path routing (routes.yml) ---

    static Router routes(String yaml) {
        return Router.fromYaml(new java.io.StringReader(yaml));
    }

    @Test
    void requestsAreRoutedByPathOnOneKeepAliveConnection() throws IOException {
        var users = backend("USERS");
        var rest = backend("REST");
        Socket client = balancer(new L7LoadBalancer(routes("""
                pools:
                  users: [%s]
                  rest:  [%s]
                routes:
                  - {prefix: /, pool: rest}
                  - {prefix: /users, pool: users}
                """.formatted(users.backend(), rest.backend())), 2_000));
        InputStream in = new BufferedInputStream(client.getInputStream());

        List<String> servedBy = new ArrayList<>();
        for (String target : List.of("/users/42?fields=name", "/hello", "/usersettings", "/users")) {
            send(client, "GET " + target + " HTTP/1.1\r\nHost: lb\r\n\r\n");
            servedBy.add(body(HttpParser.parseResponse(in, "GET")));
        }

        assertThat(servedBy).containsExactly("USERS", "REST", "REST", "USERS");
        assertThat(users.received.getFirst().target()).isEqualTo("/users/42?fields=name");   // query kept
    }

    @Test
    void pathWithNoRouteIs404AndNoBackendIsContacted() throws IOException {
        var users = backend("USERS");
        Socket client = balancer(new L7LoadBalancer(routes("""
                pools: {users: [%s]}
                routes: [{prefix: /users, pool: users}]
                """.formatted(users.backend())), 2_000));
        InputStream in = new BufferedInputStream(client.getInputStream());

        send(client, GET);                                     // GET /hello
        HttpResponse r = HttpParser.parseResponse(in, "GET");

        assertThat(r.status()).isEqualTo(404);
        assertThat(r.reason()).isEqualTo("Not Found");
        assertThat(users.received).isEmpty();
        send(client, "GET /users/1 HTTP/1.1\r\nHost: lb\r\n\r\n");   // the connection is still usable
        assertThat(HttpParser.parseResponse(in, "GET").status()).isEqualTo(200);
    }
}
