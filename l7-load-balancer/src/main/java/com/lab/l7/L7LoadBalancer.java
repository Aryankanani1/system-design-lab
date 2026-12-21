package com.lab.l7;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

// Entry point: accept client connections, parse each HTTP request, forward it to a backend, relay the response.
public class L7LoadBalancer {

    static final int CONNECT_TIMEOUT_MS = 1_000;
    static final int CLIENT_IDLE_TIMEOUT_MS = 30_000;   // close idle keep-alive connections (nginx: keepalive_timeout)

    // RFC 9110 §7.6.1: these describe one connection, not the message, so they are never forwarded.
    static final List<String> HOP_BY_HOP = List.of(
            "Connection", "Proxy-Connection", "Keep-Alive", "TE", "Transfer-Encoding", "Upgrade");

    private final List<Backend> backends;
    private final int backendTimeoutMs;
    private final AtomicInteger next = new AtomicInteger();

    L7LoadBalancer(List<Backend> backends, int backendTimeoutMs) {
        this.backends = backends;
        this.backendTimeoutMs = backendTimeoutMs;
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
                executor.execute(() -> handle(client));
            }
        }
    }

    void handle(Socket client) {
        String clientIp = ((InetSocketAddress) client.getRemoteSocketAddress()).getAddress().getHostAddress();
        try (client) {
            client.setSoTimeout(CLIENT_IDLE_TIMEOUT_MS);
            // Wrap ONCE per connection, then only ever read from `in`. The raw socket stream costs a
            // system call per byte (the parser reads byte by byte), and a fresh buffer per request would
            // throw away the start of the next keep-alive request that this one already read ahead.
            InputStream in = new BufferedInputStream(client.getInputStream());
            // Same on the way out: writeTo makes two writes (headers, body); buffered, they leave as one.
            OutputStream out = new BufferedOutputStream(client.getOutputStream());
            while (true) {
                HttpRequest req;
                try {
                    req = HttpParser.parseRequest(in, out);           // headers AND body come from `in`
                } catch (HttpParseException e) {
                    // We can't tell where a malformed request ends, so answer and close (plain() says close).
                    error(e.status(), e.getMessage()).writeTo(out);
                    out.flush();
                    return;
                }
                if (req == null) {
                    return;                                           // the client closed the connection
                }
                boolean keepAlive = req.keepAlive();                  // read it before Connection is stripped

                stripHopByHop(req.headers());
                req.headers().set("Connection", "close");            // one backend connection per request, for now
                String forwardedFor = req.header("X-Forwarded-For");
                req.headers().set("X-Forwarded-For", forwardedFor == null ? clientIp : forwardedFor + ", " + clientIp);

                HttpResponse res = forward(req);

                // The backend's "Connection: close" was about OUR connection to it, not the client's.
                stripHopByHop(res.headers());
                if (!keepAlive) {
                    res.headers().set("Connection", "close");
                } else if ("HTTP/1.0".equals(req.version())) {
                    res.headers().set("Connection", "keep-alive");    // 1.0 closes unless told otherwise
                }
                res.writeTo(out);
                out.flush();
                if (!keepAlive) {
                    return;
                }
                // Leftover bytes of the next request wait in in's buffer.
            }
        } catch (SocketTimeoutException e) {
            // idle (or too slow) client: just close the connection
        } catch (IOException e) {
            // the client went away mid-request or mid-response: nobody left to answer
        }
    }

    // Sends the request to the next backend. A connect failure means the backend never saw the request,
    // so trying the next one is safe even for POST. Once it was sent, a failure is a 502: it may have run.
    HttpResponse forward(HttpRequest req) {
        for (int attempt = 0; attempt < backends.size(); attempt++) {
            Backend b = backends.get(Math.floorMod(next.getAndIncrement(), backends.size()));
            long start = System.nanoTime();
            Socket socket = new Socket();
            try {
                socket.connect(new InetSocketAddress(b.host(), b.port()), CONNECT_TIMEOUT_MS);
            } catch (IOException e) {
                closeQuietly(socket);
                System.err.println(b + " unreachable (" + e.getMessage() + "), trying the next backend");
                continue;
            }
            try (socket) {
                socket.setSoTimeout(backendTimeoutMs);
                OutputStream out = new BufferedOutputStream(socket.getOutputStream());
                req.writeTo(out);
                out.flush();
                HttpResponse res = HttpParser.parseResponse(new BufferedInputStream(socket.getInputStream()), req.method());
                System.err.printf("%s %s -> %s %d %dms%n",
                        req.method(), req.target(), b, res.status(), (System.nanoTime() - start) / 1_000_000);
                return res;
            } catch (SocketTimeoutException e) {
                return error(504, b + " did not answer within " + backendTimeoutMs + " ms");
            } catch (HttpParseException e) {
                return error(e.status(), e.getMessage());             // 502 from parseResponse
            } catch (IOException e) {
                return error(502, b + " failed mid-request: " + e.getMessage());
            }
        }
        return error(502, "no backend reachable");
    }

    static void stripHopByHop(HttpHeaders headers) {
        // "Connection: close, X-Foo" also makes X-Foo hop-by-hop
        for (String value : headers.getAll("Connection")) {
            for (String name : value.split(",")) {
                headers.remove(name.strip());
            }
        }
        HOP_BY_HOP.forEach(headers::remove);
    }

    static HttpResponse error(int status, String message) {
        String reason = switch (status) {
            case 400 -> "Bad Request";
            case 413 -> "Content Too Large";
            case 431 -> "Request Header Fields Too Large";
            case 501 -> "Not Implemented";
            case 502 -> "Bad Gateway";
            case 504 -> "Gateway Timeout";
            case 505 -> "HTTP Version Not Supported";
            default -> "Error";
        };
        return HttpResponse.plain(status, reason, message);
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
