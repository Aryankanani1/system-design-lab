package com.lab.l7;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import com.lab.l7.routing.Router;
import com.lab.l7.upstream.Backend;
import com.lab.l7.upstream.BackendClient;
import com.lab.l7.upstream.PassiveHealth;

// Entry point: accept client connections and hand each one to the ClientHandler on its own virtual thread.
//   ClientHandler  the request loop for one client connection, and the retry across backends
//   Router         which pool a path goes to (routes.yml)
//   BackendClient  one request to one backend
//   Strategy       which backend in a pool is next (RoundRobin)
//   PassiveHealth  which backends are skipped for now, judged from real traffic
public class L7LoadBalancer {

    // Passive health: eject a backend after this many failures in a row, for this long.
    // (nginx defaults to max_fails=1 fail_timeout=10s; Envoy to 5 failures and 30 s.)
    static final int MAX_FAILS = 3;
    static final Duration EJECT_FOR = Duration.ofSeconds(10);

    private final ClientHandler handler;

    L7LoadBalancer(Router router, int backendTimeoutMs) {
        this.handler = new ClientHandler(router, new BackendClient(backendTimeoutMs),
                new PassiveHealth(MAX_FAILS, EJECT_FOR));
    }

    // One catch-all route to these backends, for when routing doesn't matter.
    L7LoadBalancer(List<Backend> backends, int backendTimeoutMs) {
        this(Router.single(backends), backendTimeoutMs);
    }

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8081"));
        Router router;
        try {
            router = loadRoutes();
        } catch (IOException | RuntimeException e) {
            // A bad routes file should say what's wrong in one line, not as a stack trace.
            System.err.println("cannot load routes: " + e.getMessage());
            System.exit(1);
            return;
        }
        System.err.print("L7 load balancer on :" + port + "\n" + router);
        new L7LoadBalancer(router, 10_000).serve(new ServerSocket(port));
    }

    // ROUTES=/path/to/routes.yml if set (e.g. mounted into a container), else the routes.yml in the jar.
    static Router loadRoutes() throws IOException {
        String file = System.getenv("ROUTES");
        if (file != null) {
            if (!Files.isReadable(Path.of(file))) {
                throw new IllegalStateException("ROUTES=" + file + " is not a readable file");
            }
            try (Reader r = Files.newBufferedReader(Path.of(file))) {
                return Router.fromYaml(r);
            }
        }
        try (InputStream in = L7LoadBalancer.class.getResourceAsStream("/routes.yml")) {
            if (in == null) {
                throw new IllegalStateException("routes.yml is not on the classpath and ROUTES is not set");
            }
            return Router.fromYaml(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    void serve(ServerSocket server) throws IOException {
        try (server; var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            while (!server.isClosed()) {
                Socket client;
                try {
                    client = server.accept();
                } catch (IOException e) {
                    if (server.isClosed()) {
                        return;
                    }
                    // e.g. "Too many open files": log and keep serving instead of letting main() exit
                    System.err.println("accept failed: " + e.getMessage());
                    continue;
                }
                executor.execute(() -> handler.handle(client));
            }
        }
    }
}
