package com.lab.l7.http;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class HttpParser {

    static final int MAX_LINE_BYTES = 8 * 1024;
    static final int MAX_HEADERS = 100;
    static final int MAX_BODY_BYTES = 10 * 1024 * 1024;

    private HttpParser() {
    }

    public static HttpRequest parseRequest(InputStream in) throws IOException {
        return parseRequest(in, OutputStream.nullOutputStream());
    }

    // toClient is only used to answer "Expect: 100-continue" before reading the body.
    public static HttpRequest parseRequest(InputStream in, OutputStream toClient) throws IOException {
        String line = readLine(in, true);
        // Clients may send stray empty lines between keep-alive requests; skip them.
        while (line != null && line.isEmpty()) {
            line = readLine(in, true);
        }
        if (line == null) {
            return null;
        }
        // "GET /users/42 HTTP/1.1" -> exactly 3 parts separated by single spaces
        String[] parts = line.split(" ", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || !isHttpVersion(parts[2])) {
            throw new HttpParseException(400, "malformed request line: " + line);
        }
        // Well-formed but not what we speak (HTTP/2.0, HTTP/0.9): 505. RFC 9112 would let us read HTTP/1.2
        // as 1.1, but we only accept the two versions we actually implement.
        if (!isSupportedVersion(parts[2])) {
            throw new HttpParseException(505, "unsupported HTTP version: " + parts[2]);
        }
        HttpHeaders headers = readHeaders(in);
        // RFC 9112 §3.2: HTTP/1.1 needs a Host, and more than one is always an error.
        int hosts = headers.getAll("Host").size();
        if (hosts > 1 || (hosts == 0 && "HTTP/1.1".equals(parts[2]))) {
            throw new HttpParseException(400, "expected exactly one Host header, got " + hosts);
        }
        boolean hasBody = headers.contains("Content-Length") || headers.contains("Transfer-Encoding");
        if (hasBody && "HTTP/1.1".equals(parts[2]) && headers.hasToken("Expect", "100-continue")) {
            // The client holds its body back until it sees a 100. We buffer the whole body
            // before forwarding, so we answer it here instead of waiting for the backend.
            toClient.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            toClient.flush();
        }
        // The backend gets the complete body in one go, so it must not send its own 100.
        headers.remove("Expect");
        byte[] body = readBody(in, headers, false);
        return new HttpRequest(parts[0], parts[1], parts[2], headers, body);
    }

    public static HttpResponse parseResponse(InputStream in, String requestMethod) throws IOException {
        try {
            while (true) {
                HttpResponse response = readResponse(in, requestMethod);
                // 1xx (100 Continue, 103 Early Hints) are interim: the real response follows on the
                // same connection. 101 is final: after it the connection is no longer HTTP.
                if (response.status() / 100 != 1 || response.status() == 101) {
                    return response;
                }
            }
        } catch (HttpParseException e) {
            // A malformed response is the backend's fault, not the client's: 502 Bad Gateway.
            throw new HttpParseException(502, "bad response from backend: " + e.getMessage());
        }
    }

    private static HttpResponse readResponse(InputStream in, String requestMethod) throws IOException {
        String line = readLine(in, false);
        // "HTTP/1.1 200 OK"; the reason phrase is optional (Tomcat sends "HTTP/1.1 200 ")
        String[] parts = line.split(" ", 3);
        if (parts.length < 2 || !isSupportedVersion(parts[0])) {
            throw new HttpParseException(502, "malformed status line: " + line);
        }
        // Exactly three digits, 100-599 (RFC 9110 §15). parseInt alone would take "+20" or "2000".
        if (parts[1].length() != 3 || !onlyDigits(parts[1], false)) {
            throw new HttpParseException(502, "bad status code: " + parts[1]);
        }
        int status = Integer.parseInt(parts[1]);
        if (status < 100 || status > 599) {
            throw new HttpParseException(502, "status code out of range: " + status);
        }
        String reason;
        if (parts.length == 3) {
            reason = parts[2];
        } else {
            reason = "";
        }
        HttpHeaders headers = readHeaders(in);
        boolean noBody = "HEAD".equals(requestMethod) || status / 100 == 1 || status == 204 || status == 304;
        byte[] body = noBody ? new byte[0] : readBody(in, headers, true);
        return new HttpResponse(parts[0], status, reason, headers, body);
    }

    // Header lines up to the empty line that ends them.
    private static HttpHeaders readHeaders(InputStream in) throws IOException {
        HttpHeaders headers = new HttpHeaders();
        while (true) {
            String line = readLine(in, false);
            if (line.isEmpty()) {
                return headers;
            }
            if (headers.size() >= MAX_HEADERS) {
                throw new HttpParseException(431, "more than " + MAX_HEADERS + " headers");
            }
            if (line.charAt(0) == ' ' || line.charAt(0) == '\t') {
                throw new HttpParseException(400, "folded header lines are not allowed");
            }
            int colon = line.indexOf(':');                       // split on the FIRST colon only:
            if (colon <= 0) {                                    // "Host: localhost:8080"
                throw new HttpParseException(400, "malformed header: " + line);
            }
            String name = line.substring(0, colon);
            if (!name.equals(name.strip()) || name.contains(" ")) {
                // "Content-Length : 5" must be rejected: proxies and servers that read it
                // differently are how request-smuggling attacks work.
                throw new HttpParseException(400, "whitespace in header name: " + name);
            }
            headers.add(name, line.substring(colon + 1).strip());
        }
    }

    // The body, framed by Transfer-Encoding: chunked, by Content-Length, or (responses only) by the close.
    private static byte[] readBody(InputStream in, HttpHeaders headers, boolean isResponse) throws IOException {
        String transferEncoding = headers.get("Transfer-Encoding");
        List<String> lengths = headers.getAll("Content-Length");

        if (transferEncoding != null) {
            if (!lengths.isEmpty()) {
                throw new HttpParseException(400, "both Transfer-Encoding and Content-Length");
            }
            // Only plain "chunked". "chunked, gzip" would leave gzip bytes the backend can't know about,
            // and any coding list two parsers could read differently is a request-smuggling risk.
            List<String> codings = headers.getAll("Transfer-Encoding");
            if (codings.size() != 1 || !codings.get(0).equalsIgnoreCase("chunked")) {
                throw new HttpParseException(501, "unsupported Transfer-Encoding: " + codings);
            }
            byte[] body = readChunked(in);
            headers.remove("Transfer-Encoding");
            headers.set("Content-Length", String.valueOf(body.length));
            return body;
        }
        if (!lengths.isEmpty()) {
            long length = parseContentLength(lengths);
            byte[] body = in.readNBytes((int) length);
            if (body.length < length) {
                throw new EOFException("connection closed after " + body.length + " of " + length + " body bytes");
            }
            return body;
        }
        if (isResponse) {
            byte[] body = in.readNBytes(MAX_BODY_BYTES + 1);     // read until the backend closes
            if (body.length > MAX_BODY_BYTES) {
                throw new HttpParseException(502, "response body over " + MAX_BODY_BYTES + " bytes");
            }
            headers.set("Content-Length", String.valueOf(body.length));
            // The body ended because the backend closed the connection, so that connection is used up.
            // Saying so here keeps a connection pool from reusing it (closeAfter() reads this).
            headers.set("Connection", "close");
            return body;
        }
        return new byte[0];
    }

    private static long parseContentLength(List<String> values) throws IOException {
        long length = -1;
        for (String v : values) {                              // repeated headers must all agree
            if (!onlyDigits(v, false)) {
                throw new HttpParseException(400, "bad Content-Length: " + v);
            }
            long n;
            try {
                n = Long.parseLong(v);
            } catch (NumberFormatException e) {                // only digits, so it overflowed a long
                throw new HttpParseException(413, "Content-Length too large: " + v);
            }
            if (length >= 0 && n != length) {
                throw new HttpParseException(400, "bad or conflicting Content-Length: " + values);
            }
            length = n;
        }
        if (length > MAX_BODY_BYTES) {
            throw new HttpParseException(413, "body of " + length + " bytes is over the limit");
        }
        return length;
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readLine(in, false);
            int semicolon = sizeLine.indexOf(';');               // ignore chunk extensions
            String hex = (semicolon >= 0 ? sizeLine.substring(0, semicolon) : sizeLine).strip();
            if (!onlyDigits(hex, true)) {
                throw new HttpParseException(400, "bad chunk size: " + sizeLine);
            }
            int size;
            try {
                size = Integer.parseInt(hex, 16);
            } catch (NumberFormatException e) {                // only hex digits, so it overflowed an int
                throw new HttpParseException(413, "chunk size too large: " + sizeLine);
            }
            if (body.size() + (long) size > MAX_BODY_BYTES) {
                throw new HttpParseException(413, "chunked body over the limit");
            }
            if (size == 0) {
                // Skip trailer fields, but not forever: they count against the same limit as headers.
                int trailers = 0;
                while (!readLine(in, false).isEmpty()) {
                    if (++trailers > MAX_HEADERS) {
                        throw new HttpParseException(431, "more than " + MAX_HEADERS + " trailer lines");
                    }
                }
                return body.toByteArray();
            }
            byte[] chunk = in.readNBytes(size);
            if (chunk.length < size) {
                throw new EOFException("connection closed inside a chunk");
            }
            body.write(chunk);
            if (!readLine(in, false).isEmpty()) {
                throw new HttpParseException(400, "missing CRLF after chunk");
            }
        }
    }

    // "HTTP/x.y" with one digit on each side (RFC 9112 §2.3). The name is case-sensitive.
    private static boolean isHttpVersion(String s) {
        return s.length() == 8 && s.startsWith("HTTP/") && s.charAt(6) == '.'
                && onlyDigits(s.substring(5, 6), false) && onlyDigits(s.substring(7), false);
    }

    private static boolean isSupportedVersion(String s) {
        return s.equals("HTTP/1.1") || s.equals("HTTP/1.0");
    }

    // ASCII digits only (plus a-f/A-F when hex). Long.parseLong alone would also accept "+5" and "-0",
    // and if we read a length differently from the backend, they disagree on where the body ends.
    private static boolean onlyDigits(String s, boolean hex) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean digit = c >= '0' && c <= '9';
            boolean hexLetter = hex && ((c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'));
            if (!digit && !hexLetter) {
                return false;
            }
        }
        return true;
    }

    // One line up to "\n", without the line ending. A bare "\n" is accepted as well as "\r\n" (RFC 9112 §2.2).
    // null only when eofOk and the stream ended before the line started.
    static String readLine(InputStream in, boolean eofOk) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(64);
        while (true) {
            int b = in.read();
            if (b == -1) {
                if (eofOk && line.size() == 0) {
                    return null;
                }
                throw new EOFException("Connection closed in the middle of the line");
            }
            if (b == '\n') {
                break;
            }
            if (line.size() >= MAX_LINE_BYTES) {
                throw new HttpParseException(431, "line longer than " + MAX_LINE_BYTES + " bytes");
            }
            line.write(b);
        }
        byte[] bytes = line.toByteArray();
        int len = bytes.length;
        if (len > 0 && bytes[len - 1] == '\r') {
            len--;
        }
        return new String(bytes, 0, len, StandardCharsets.ISO_8859_1);
    }
}
