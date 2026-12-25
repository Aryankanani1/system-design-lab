package com.lab.l7.upstream;

import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.time.Duration;
import java.util.Set;
import com.lab.l7.http.HttpParser;
import com.lab.l7.http.HttpRequest;
import com.lab.l7.http.HttpResponse;
import com.lab.l7.upstream.ConnectionPool.Connection;

// Sends one request to one backend and reads its response, reusing a pooled keep-alive connection when
// there is one.
public class BackendClient {

    static final int CONNECT_TIMEOUT_MS = 1_000;
    static final int MAX_IDLE_PER_BACKEND = 32;
    // Below Tomcat's 60 s keep-alive timeout (measured), so we drop idle connections before it does.
    static final Duration IDLE_TIMEOUT = Duration.ofSeconds(30);

    // Methods that mean the same thing when sent twice (RFC 9110 §9.2.2), so a retry can't do harm.
    static final Set<String> IDEMPOTENT = Set.of("GET", "HEAD", "OPTIONS", "TRACE", "PUT", "DELETE");

    // The connect failed, so the backend never saw the request: trying another one is safe, even for POST.
    // A separate type because a connect timeout and a read timeout are both SocketTimeoutException,
    // and only the first one may be retried.
    public static final class Unreachable extends IOException {
        Unreachable(Backend b, IOException cause) {
            super(b + " unreachable (" + cause.getMessage() + ")", cause);
        }
    }

    private final int timeoutMs;
    private final ConnectionPool pool;

    public BackendClient(int timeoutMs) {
        this(timeoutMs, new ConnectionPool(MAX_IDLE_PER_BACKEND, IDLE_TIMEOUT));
    }

    BackendClient(int timeoutMs, ConnectionPool pool) {
        this.timeoutMs = timeoutMs;
        this.pool = pool;
    }

    public int timeoutMs() {
        return timeoutMs;
    }

    // Throws Unreachable if a new connection can't be opened; SocketTimeoutException if the backend is too
    // slow to answer; HttpParseException (502) for a malformed reply; any other IOException if it fails
    // mid-request.
    public HttpResponse send(Backend b, HttpRequest req) throws IOException {
        long start = System.nanoTime();
        Connection pooled = pool.poll(b);
        if (pooled != null) {
            try {
                return exchange(pooled, req, start);
            } catch (IOException e) {
                // A pooled connection can be stale: the backend closed it while it sat idle, and we only
                // learn that now. The request most likely never reached the app, but we can't prove it, so
                // only idempotent requests get a second try on a fresh connection (Go's http.Transport does
                // the same). The backend probably restarted, so its other idle connections go too.
                if (!isStale(e)) {
                    throw e;
                }
                pool.clear(b);
                if (!IDEMPOTENT.contains(req.method())) {
                    throw e;
                }
            }
        }
        return exchange(connect(b), req, start);
    }

    private Connection connect(Backend b) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(b.host(), b.port()), CONNECT_TIMEOUT_MS);
        } catch (IOException e) {
            socket.close();
            throw new Unreachable(b, e);
        }
        return new Connection(b, socket);
    }

    private HttpResponse exchange(Connection c, HttpRequest req, long start) throws IOException {
        try {
            c.requests++;
            c.socket.setSoTimeout(timeoutMs);
            req.writeTo(c.out);
            c.out.flush();
            HttpResponse res = HttpParser.parseResponse(c.in, req.method());
            // Reuse only if the backend didn't ask to close (e.g. Tomcat on a connection's 100th response).
            if (res.closeAfter()) {
                c.close();
            } else {
                pool.release(c);
            }
            System.err.printf("%s %s -> %s %d %dms%n",
                    req.method(), req.target(), c.backend, res.status(), (System.nanoTime() - start) / 1_000_000);
            return res;
        } catch (IOException | RuntimeException e) {
            c.close();                                        // half-used: never back in the pool
            throw e;
        }
    }

    // The connection was gone before the reply: closed (EOF) or reset by the other side. A timeout is not
    // stale (the backend is slow), and a malformed reply is not either (the backend is broken).
    static boolean isStale(IOException e) {
        return e instanceof EOFException || e instanceof SocketException;
    }
}
