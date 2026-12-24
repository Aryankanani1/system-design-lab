package com.lab.l7;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.List;
import com.lab.l7.http.HttpHeaders;
import com.lab.l7.http.HttpParseException;
import com.lab.l7.http.HttpParser;
import com.lab.l7.http.HttpRequest;
import com.lab.l7.http.HttpResponse;
import com.lab.l7.routing.Router;
import com.lab.l7.upstream.Backend;
import com.lab.l7.upstream.BackendClient;
import com.lab.l7.upstream.Pool;

// The request loop for ONE client connection: parse a request, forward it, relay the reply,
// and repeat while the client keeps the connection open. One instance serves every connection.
public class ClientHandler {

    static final int CLIENT_IDLE_TIMEOUT_MS = 30_000;   // close idle keep-alive connections (nginx: keepalive_timeout)

    // RFC 9110 §7.6.1: these describe one connection, not the message, so they are never forwarded.
    static final List<String> HOP_BY_HOP = List.of(
            "Connection", "Proxy-Connection", "Keep-Alive", "TE", "Transfer-Encoding", "Upgrade");

    private final Router router;
    private final BackendClient backendClient;

    ClientHandler(Router router, BackendClient backendClient) {
        this.router = router;
        this.backendClient = backendClient;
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

    // Routes the request to a pool, then tries that pool's backends in strategy order until one can be
    // reached. Only Unreachable moves on to the next backend; once the request was sent, a failure is
    // final (502, or 504 for a timeout): it may have run.
    HttpResponse forward(HttpRequest req) {
        Pool pool = router.route(req.path());                    // path() drops the query string
        if (pool == null) {
            return error(404, "no route for " + req.path());
        }
        for (int attempt = 0; attempt < pool.backends().size(); attempt++) {
            Backend b = pool.next();
            try {
                return backendClient.send(b, req);
            } catch (BackendClient.Unreachable e) {
                System.err.println(e.getMessage() + ", trying the next backend");
            } catch (SocketTimeoutException e) {
                return error(504, b + " did not answer within " + backendClient.timeoutMs() + " ms");
            } catch (HttpParseException e) {
                return error(e.status(), e.getMessage());             // 502 from parseResponse
            } catch (IOException e) {
                return error(502, b + " failed mid-request: " + e.getMessage());
            }
        }
        return error(502, "no backend in pool " + pool.name() + " reachable");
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
            case 404 -> "Not Found";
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
}
