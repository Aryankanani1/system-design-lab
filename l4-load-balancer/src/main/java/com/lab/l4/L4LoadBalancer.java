package com.lab.l4;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.Executors;

public class L4LoadBalancer {
    public static void main(String[] args) throws IOException {
        List<Backend> backends = List.of(
                new Backend("localhost", 9001),
                new Backend("localhost", 9002),
                new Backend("localhost", 9003));
        Strategy strategy = new RoundRobin();
        new HealthChecker(backends).start();

        try (var server = new ServerSocket(8080);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            while (true) {
                Socket client = server.accept();               // wait for a client
                List<Backend> healthy = backends.stream().filter(Backend::isHealthy).toList();
                // execute, not submit: submit stores an uncaught exception in a Future nobody reads
                executor.execute(() -> handle(client, healthy, strategy));
            }
        }
    }

    // Owns the client socket: whatever happens in here (no backend, a bug in pick), it gets closed.
    static void handle(Socket client, List<Backend> healthy, Strategy strategy) {
        try (client) {
            if (healthy.isEmpty()) {
                // Nothing to forward to: close right away, like HAProxy in TCP mode with no server up.
                System.err.println("no healthy backend, closing " + client.getRemoteSocketAddress());
                return;
            }
            proxy(client, strategy.pick(healthy));
        } catch (IOException ignored) { }   // only close() can throw here
    }

    static void proxy(Socket client, Backend b) {
        try (Socket backend = new Socket()) {
            backend.connect(new InetSocketAddress(b.host(), b.port()), 2000); // 2 s connect timeout
            Thread up = Thread.startVirtualThread(() -> pipe(client, backend)); // client -> backend
            pipe(backend, client);                                              // backend -> client
            up.join();
        } catch (IOException | InterruptedException e) {
            System.err.println("connection to " + b + " failed: " + e.getMessage());
        }
    }

    static void pipe(Socket from, Socket to) {
        try {
            from.getInputStream().transferTo(to.getOutputStream());
            to.shutdownOutput();   // "half-close": tell the other side we're done sending
        } catch (IOException ignored) { }
    }
}
