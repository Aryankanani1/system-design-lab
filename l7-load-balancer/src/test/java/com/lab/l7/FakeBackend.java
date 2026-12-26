package com.lab.l7;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import com.lab.l7.http.HttpParser;
import com.lab.l7.http.HttpRequest;
import com.lab.l7.http.HttpResponse;
import com.lab.l7.upstream.Backend;

// A tiny HTTP server for tests: answers every request with its own name and remembers what it received.
public final class FakeBackend implements AutoCloseable {

    // What the fake does with the connection after answering.
    public enum Mode {
        CLOSE,            // says "Connection: close" and closes: never pooled
        KEEP_ALIVE,       // keeps the connection open for more requests, like Tomcat
        CLOSE_SILENTLY    // closes without saying so: how a pooled connection looks after a backend restart
    }

    public final List<HttpRequest> received = new CopyOnWriteArrayList<>();
    public final AtomicInteger connections = new AtomicInteger();   // TCP connections accepted
    public volatile int delayMs;
    public volatile int status = 200;                               // what every reply says

    private final ServerSocket server = new ServerSocket(0);
    private final String name;
    private final Mode mode;

    public FakeBackend(String name) throws IOException {
        this(name, Mode.CLOSE);
    }

    public FakeBackend(String name, Mode mode) throws IOException {
        this.name = name;
        this.mode = mode;
        Thread.ofVirtual().start(this::acceptLoop);
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                connections.incrementAndGet();
                Thread.ofVirtual().start(() -> serve(s));
            } catch (IOException e) {
                // closed by the test
            }
        }
    }

    private void serve(Socket s) {
        try (s) {
            var in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            HttpRequest req;
            while ((req = HttpParser.parseRequest(in)) != null) {
                received.add(req);
                Thread.sleep(delayMs);
                HttpResponse res = HttpResponse.plain(status, status == 200 ? "OK" : "Error", name);   // says Connection: close
                if (mode != Mode.CLOSE) {
                    res.headers().remove("Connection");
                }
                res.writeTo(out);
                out.flush();
                if (mode != Mode.KEEP_ALIVE) {
                    return;
                }
            }
        } catch (Exception e) {
            // the balancer gave up on us, or the test is over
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
