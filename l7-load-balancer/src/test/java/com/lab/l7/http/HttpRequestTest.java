package com.lab.l7.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class HttpRequestTest {

    @Test
    void writeToProducesAValidRequestLineHeadersAndBody() throws IOException {
        var headers = new HttpHeaders();
        headers.add("Host", "backend-1");
        headers.add("Content-Length", "2");
        var request = new HttpRequest("POST", "/users?id=42", "HTTP/1.1", headers,
                "hi".getBytes(StandardCharsets.UTF_8));

        var out = new ByteArrayOutputStream();
        request.writeTo(out);

        assertThat(out.toString(StandardCharsets.ISO_8859_1)).isEqualTo(
                "POST /users?id=42 HTTP/1.1\r\n"
                        + "Host: backend-1\r\n"
                        + "Content-Length: 2\r\n"
                        + "\r\n"
                        + "hi");
    }
}
