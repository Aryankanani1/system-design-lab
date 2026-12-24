package com.lab.l7.upstream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import com.lab.l7.http.HttpParser;
import com.lab.l7.http.HttpRequest;
import com.lab.l7.http.HttpResponse;

// Sends one request to one backend on a fresh connection and reads its response.
public class BackendClient {

    static final int CONNECT_TIMEOUT_MS = 1_000;

    // The connect failed, so the backend never saw the request: trying another one is safe, even for POST.
    // A separate type because a connect timeout and a read timeout are both SocketTimeoutException,
    // and only the first one may be retried.
    public static final class Unreachable extends IOException {
        Unreachable(Backend b, IOException cause) {
            super(b + " unreachable (" + cause.getMessage() + ")", cause);
        }
    }

    private final int timeoutMs;

    public BackendClient(int timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public int timeoutMs() {
        return timeoutMs;
    }

    // Throws Unreachable if the connect fails; SocketTimeoutException if the backend is too slow to answer;
    // HttpParseException (502) for a malformed reply; any other IOException if it fails mid-request.
    public HttpResponse send(Backend b, HttpRequest req) throws IOException {
        long start = System.nanoTime();
        try (Socket socket = new Socket()) {
            try {
                socket.connect(new InetSocketAddress(b.host(), b.port()), CONNECT_TIMEOUT_MS);
            } catch (IOException e) {
                throw new Unreachable(b, e);
            }
            socket.setSoTimeout(timeoutMs);
            OutputStream out = new BufferedOutputStream(socket.getOutputStream());
            req.writeTo(out);
            out.flush();
            HttpResponse res = HttpParser.parseResponse(new BufferedInputStream(socket.getInputStream()), req.method());
            System.err.printf("%s %s -> %s %d %dms%n",
                    req.method(), req.target(), b, res.status(), (System.nanoTime() - start) / 1_000_000);
            return res;
        }
    }
}
