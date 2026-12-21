package com.lab.l7;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.Executors;

// Entry point: accept client connections and hand each one to the ClientHandler on its own virtual thread.
//   ClientHandler  the request loop for one client connection, and the retry across backends
//   BackendClient  one request to one backend
//   Strategy       which backend is next (RoundRobin)
public class L7LoadBalancer {

    private final ClientHandler handler;

    L7LoadBalancer(List<Backend> backends, int backendTimeoutMs) {
        this.handler = new ClientHandler(backends, new RoundRobin(), new BackendClient(backendTimeoutMs));
    }

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8081"));
        List<Backend> backends = Backend.parseList(
                System.getenv().getOrDefault("BACKENDS", "localhost:9001,localhost:9002,localhost:9003"));
        System.err.println("L7 load balancer on :" + port + " -> " + backends);
        new L7LoadBalancer(backends, 10_000).serve(new ServerSocket(port));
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
