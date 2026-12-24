package com.lab.l7;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import com.lab.l7.http.HttpParser;
import com.lab.l7.http.HttpRequest;
import com.lab.l7.http.HttpResponse;
import com.lab.l7.upstream.Backend;

// A tiny HTTP server for tests: answers every request with its own name and remembers what it received.
public final class FakeBackend implements AutoCloseable {

    public final List<HttpRequest> received = new CopyOnWriteArrayList<>();
    public volatile int delayMs;

    private final ServerSocket server = new ServerSocket(0);
    private final String name;

    public FakeBackend(String name) throws IOException {
        this.name = name;
        Thread.ofVirtual().start(this::serve);
    }

    private void serve() {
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

    public Backend backend() {
        return new Backend("localhost", server.getLocalPort());
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
