package com.lab.l7;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

    // --- Expect: 100-continue (review item 4) ---

    @Test
    void expectContinueIsAnsweredByUsAndNotForwarded() throws IOException {
        var toClient = new ByteArrayOutputStream();

        HttpRequest r = HttpParser.parseRequest(stream(
                "POST /users HTTP/1.1\r\nHost: x\r\nExpect: 100-continue\r\nContent-Length: 5\r\n\r\nhello"), toClient);

        assertThat(toClient.toString(StandardCharsets.ISO_8859_1)).isEqualTo("HTTP/1.1 100 Continue\r\n\r\n");
        assertThat(r.headers().contains("Expect")).isFalse();
        assertThat(r.body()).asString(StandardCharsets.ISO_8859_1).isEqualTo("hello");
    }

    @Test
    void noContinueIsSentWithoutExpectOrWithoutABody() throws IOException {
        var toClient = new ByteArrayOutputStream();

        HttpParser.parseRequest(stream("POST /a HTTP/1.1\r\nHost: x\r\nContent-Length: 2\r\n\r\nhi"), toClient);
        HttpParser.parseRequest(stream("GET /b HTTP/1.1\r\nHost: x\r\nExpect: 100-continue\r\n\r\n"), toClient);

        assertThat(toClient.size()).isZero();
    }

    @Test
    void interimResponsesAreSkippedUpToTheFinalOne() throws IOException {
        InputStream backend = stream("HTTP/1.1 100 \r\n\r\n"
                + "HTTP/1.1 103 Early Hints\r\nLink: </app.css>; rel=preload\r\n\r\n"
                + "HTTP/1.1 200 \r\nContent-Length: 2\r\n\r\nok");

        HttpResponse r = HttpParser.parserResponse(backend, "POST");

        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body()).asString(StandardCharsets.ISO_8859_1).isEqualTo("ok");
        assertThat(backend.read()).isEqualTo(-1);              // nothing left over for the next request
    }

    @Test
    void switchingProtocolsIsReturnedNotSkipped() throws IOException {
        HttpResponse r = HttpParser.parserResponse(
                stream("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n"), "GET");

        assertThat(r.status()).isEqualTo(101);
    }

    // --- backend errors are 502 (review item 5) ---

    @Test
    void malformedBackendResponseIsReportedAs502() {
        assertThatThrownBy(() -> HttpParser.parserResponse(
                stream("HTTP/1.1 200 OK\r\nContent-Length: 3\r\nTransfer-Encoding: chunked\r\n\r\n"), "GET"))
                .isInstanceOfSatisfying(HttpParseException.class, e -> assertThat(e.status()).isEqualTo(502));
    }

    @Test
    void malformedClientRequestIsStillA400() {
        assertThatThrownBy(() -> HttpParser.parseRequest(
                stream("POST / HTTP/1.1\r\nHost: x\r\nContent-Length: 3\r\nTransfer-Encoding: chunked\r\n\r\n")))
                .isInstanceOfSatisfying(HttpParseException.class, e -> assertThat(e.status()).isEqualTo(400));
    }
}
