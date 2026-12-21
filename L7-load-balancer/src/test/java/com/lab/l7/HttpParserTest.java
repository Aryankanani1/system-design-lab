package com.lab.l7;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class HttpParserTest {

    static InputStream stream(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    @Test
    void requestLineIsSplitIntoMethodTargetAndVersion() throws IOException {
        HttpRequest r = HttpParser.parseRequest(stream("GET /users/42?x=1 HTTP/1.1\r\nHost: backend-1\r\n\r\n"));

        assertThat(r.method()).isEqualTo("GET");
        assertThat(r.target()).isEqualTo("/users/42?x=1");
        assertThat(r.version()).isEqualTo("HTTP/1.1");
        assertThat(r.path()).isEqualTo("/users/42");
    }

    @Test
    void parsedRequestIsForwardedUnchanged() throws IOException {
        String wire = "POST /users HTTP/1.1\r\nHost: backend-1\r\nContent-Length: 5\r\n\r\nhello";

        var out = new ByteArrayOutputStream();
        HttpParser.parseRequest(stream(wire)).writeTo(out);

        assertThat(out.toString(StandardCharsets.ISO_8859_1)).isEqualTo(wire);
    }
}
