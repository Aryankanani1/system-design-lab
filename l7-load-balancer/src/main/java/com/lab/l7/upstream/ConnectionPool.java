package com.lab.l7.upstream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.time.Duration;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.LongSupplier;

// Idle keep-alive connections to each backend, kept for reuse so most requests skip the TCP handshake.
// Like nginx's upstream `keepalive 32`, Envoy's per-cluster connection pools, and every HTTP client and
// database driver. This class only stores and evicts; BackendClient opens connections and uses them.
public final class ConnectionPool {

    // One backend connection and its streams. The streams are made once per connection, as on the client
    // side: a buffer made per request could swallow the start of the next response.
    public static final class Connection implements Closeable {
        final Backend backend;
        final Socket socket;
        final InputStream in;
        final OutputStream out;
        int requests;                                         // sent on this connection so far
        long idleSince;

        Connection(Backend backend, Socket socket) throws IOException {
            this.backend = backend;
            this.socket = socket;
            this.in = new BufferedInputStream(socket.getInputStream());
            this.out = new BufferedOutputStream(socket.getOutputStream());
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private final int maxIdlePerBackend;
    private final long idleTimeoutNanos;
    private final LongSupplier clock;
    private final Map<Backend, Deque<Connection>> idle = new ConcurrentHashMap<>();

    public ConnectionPool(int maxIdlePerBackend, Duration idleTimeout) {
        this(maxIdlePerBackend, idleTimeout, System::nanoTime);
    }

    ConnectionPool(int maxIdlePerBackend, Duration idleTimeout, LongSupplier clock) {
        this.maxIdlePerBackend = maxIdlePerBackend;
        this.idleTimeoutNanos = idleTimeout.toNanos();
        this.clock = clock;
    }

    // An idle connection to `b`, or null if there is none worth reusing. Newest first: the connection
    // used most recently is the least likely to have been closed by the backend in the meantime.
    Connection poll(Backend b) {
        Deque<Connection> q = idle.get(b);
        if (q == null) {
            return null;
        }
        Connection c;
        while ((c = q.pollFirst()) != null) {
            if (!expired(c)) {
                return c;
            }
            c.close();
        }
        return null;
    }

    // Puts a connection back after a complete exchange. Over the limit it is closed instead.
    void release(Connection c) {
        c.idleSince = clock.getAsLong();
        Deque<Connection> q = idle.computeIfAbsent(c.backend, k -> new ConcurrentLinkedDeque<>());
        // The oldest connections sit at the back, where poll() rarely reaches them: evict expired ones
        // here, or they would hold a socket each until the backend gives up on them.
        Connection oldest;
        while ((oldest = q.peekLast()) != null && expired(oldest)) {
            if (q.removeLastOccurrence(oldest)) {
                oldest.close();
            }
        }
        if (q.size() < maxIdlePerBackend) {
            q.addFirst(c);
        } else {
            c.close();
        }
    }

    // Drops every idle connection to `b`, e.g. after one turned out stale: the backend probably restarted.
    void clear(Backend b) {
        Deque<Connection> q = idle.remove(b);
        if (q != null) {
            q.forEach(Connection::close);
        }
    }

    int idleCount(Backend b) {
        Deque<Connection> q = idle.get(b);
        return q == null ? 0 : q.size();
    }

    private boolean expired(Connection c) {
        return clock.getAsLong() - c.idleSince >= idleTimeoutNanos;
    }
}

