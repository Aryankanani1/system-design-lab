package com.lab.l7.http;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public record HttpResponse(
        String version,
        int status,
        String reason,
        HttpHeaders headers,
        byte[] body) {

    public String header(String name) {
        return headers.get(name);
    }

    // Does the backend want to close the connection after this response?
    public boolean closeAfter() {
        if (headers.hasToken("Connection", "close")) {
            return true;
        } else if ("HTTP/1.0".equals(version) && !headers.hasToken("Connection", "keep-alive")) {
            return true;
        }
        return false;
    }

    public void writeTo(OutputStream out) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append(version).append(' ').append(status).append(' ').append(reason).append("\r\n");
        headers.appendTo(sb);
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
    }

    // A small text/plain response the load balancer writes itself (errors, 404).
    public static HttpResponse plain(int status, String reason, String message) {
        byte[] body = (message + "\n").getBytes(StandardCharsets.UTF_8);
        HttpHeaders h = new HttpHeaders();
        h.add("Content-Type", "text/plain; charset=utf-8");
        h.add("Content-Length", String.valueOf(body.length));
        h.add("Connection", "close");
        return new HttpResponse("HTTP/1.1", status, reason, h, body);
    }
}
