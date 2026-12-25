package com.lab.l7.upstream;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import com.lab.l7.upstream.ConnectionPool.Connection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// The kernel accepts these connections from the listen backlog, so nobody needs to call accept().
class ConnectionPoolTest {

    final AtomicLong now = new AtomicLong();
    ServerSocket server;
    Backend backend;

    @BeforeEach
    void listen() throws IOException {
        server = new ServerSocket(0);
        backend = new Backend("localhost", server.getLocalPort());
    }

    @AfterEach
    void stop() throws IOException {
        server.close();
    }

    Connection connect() throws IOException {
        return new Connection(backend, new Socket("localhost", server.getLocalPort()));
    }

    @Test
    void theNewestIdleConnectionIsReusedFirst() throws IOException {
        var pool = new ConnectionPool(32, Duration.ofSeconds(30), now::get);
        Connection older = connect();
        Connection newer = connect();
        pool.release(older);
        pool.release(newer);

        assertThat(pool.poll(backend)).isSameAs(newer);
        assertThat(pool.poll(backend)).isSameAs(older);
        assertThat(pool.poll(backend)).isNull();
    }

    @Test
    void keepsAtMostMaxIdlePerBackendAndClosesTheRest() throws IOException {
        var pool = new ConnectionPool(2, Duration.ofSeconds(30), now::get);
        List<Connection> conns = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            conns.add(connect());
            pool.release(conns.getLast());
        }

        assertThat(pool.idleCount(backend)).isEqualTo(2);
        assertThat(conns.get(2).socket.isClosed()).isTrue();
    }

    @Test
    void expiredConnectionsAreClosedInsteadOfReused() throws IOException {
        var pool = new ConnectionPool(32, Duration.ofSeconds(30), now::get);
        Connection c = connect();
        pool.release(c);

        now.addAndGet(Duration.ofSeconds(30).toNanos());

        assertThat(pool.poll(backend)).isNull();
        assertThat(c.socket.isClosed()).isTrue();
    }

    @Test
    void expiredConnectionsAtTheBackAreEvictedOnRelease() throws IOException {
        var pool = new ConnectionPool(32, Duration.ofSeconds(30), now::get);
        Connection old = connect();
        pool.release(old);
        now.addAndGet(Duration.ofSeconds(31).toNanos());

        pool.release(connect());                                  // a busy pool rarely polls the oldest one

        assertThat(old.socket.isClosed()).isTrue();
        assertThat(pool.idleCount(backend)).isEqualTo(1);
    }

    @Test
    void clearClosesEveryIdleConnectionToThatBackend() throws IOException {
        var pool = new ConnectionPool(32, Duration.ofSeconds(30), now::get);
        Connection a = connect();
        Connection b = connect();
        pool.release(a);
        pool.release(b);

        pool.clear(backend);

        assertThat(pool.idleCount(backend)).isZero();
        assertThat(a.socket.isClosed() && b.socket.isClosed()).isTrue();
    }
}
