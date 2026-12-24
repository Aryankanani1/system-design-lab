package com.lab.l7.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HttpParserTest {

    static InputStream stream(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    static void assertRejected(String request, int status) {
        assertThatThrownBy(() -> HttpParser.parseRequest(stream(request)))
                .isInstanceOfSatisfying(HttpParseException.class, e -> assertThat(e.status()).isEqualTo(status));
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

    // The L7 loop relies on this: the parser never reads past the end of a request, so back-to-back
    // (keep-alive / pipelined) requests all come out of ONE buffered stream.
    @Test
    void backToBackRequestsAreReadFromOneBufferedStream() throws IOException {
        InputStream in = new BufferedInputStream(stream(
                "POST /a HTTP/1.1\r\nHost: x\r\nContent-Length: 3\r\n\r\nabc"
                        + "GET /b HTTP/1.1\r\nHost: x\r\n\r\n"
                        + "POST /c HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nhi\r\n0\r\n\r\n"));

        assertThat(HttpParser.parseRequest(in).target()).isEqualTo("/a");
        assertThat(HttpParser.parseRequest(in).target()).isEqualTo("/b");
        assertThat(HttpParser.parseRequest(in).target()).isEqualTo("/c");
        assertThat(HttpParser.parseRequest(in)).isNull();               // clean end of the connection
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

        HttpResponse r = HttpParser.parseResponse(backend, "POST");

        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body()).asString(StandardCharsets.ISO_8859_1).isEqualTo("ok");
        assertThat(backend.read()).isEqualTo(-1);              // nothing left over for the next request
    }

    @Test
    void switchingProtocolsIsReturnedNotSkipped() throws IOException {
        HttpResponse r = HttpParser.parseResponse(
                stream("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n"), "GET");

        assertThat(r.status()).isEqualTo(101);
    }

    // --- backend errors are 502 (review item 5) ---

    @Test
    void malformedBackendResponseIsReportedAs502() {
        assertThatThrownBy(() -> HttpParser.parseResponse(
                stream("HTTP/1.1 200 OK\r\nContent-Length: 3\r\nTransfer-Encoding: chunked\r\n\r\n"), "GET"))
                .isInstanceOfSatisfying(HttpParseException.class, e -> assertThat(e.status()).isEqualTo(502));
    }

    @Test
    void malformedClientRequestIsStillA400() {
        assertThatThrownBy(() -> HttpParser.parseRequest(
                stream("POST / HTTP/1.1\r\nHost: x\r\nContent-Length: 3\r\nTransfer-Encoding: chunked\r\n\r\n")))
                .isInstanceOfSatisfying(HttpParseException.class, e -> assertThat(e.status()).isEqualTo(400));
    }

    // --- Transfer-Encoding must be exactly "chunked" (review item 6) ---

    @ParameterizedTest
    @ValueSource(strings = {"chunked, gzip", "gzip, chunked", "gzip", "xchunked", "chunked\r\nTransfer-Encoding: chunked"})
    void anyTransferEncodingOtherThanPlainChunkedIs501(String te) {
        assertRejected("POST / HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: " + te + "\r\n\r\n3\r\nabc\r\n0\r\n\r\n", 501);
    }

    @Test
    void chunkedIsCaseInsensitive() throws IOException {
        HttpRequest r = HttpParser.parseRequest(stream(
                "POST / HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: Chunked\r\n\r\n3\r\nabc\r\n0\r\n\r\n"));

        assertThat(r.body()).asString(StandardCharsets.ISO_8859_1).isEqualTo("abc");
        assertThat(r.header("Content-Length")).isEqualTo("3");     // re-framed for the backend
    }

    @Test
    void unsupportedTransferEncodingFromTheBackendIs502() {
        assertThatThrownBy(() -> HttpParser.parseResponse(
                stream("HTTP/1.1 200 OK\r\nTransfer-Encoding: gzip\r\n\r\n"), "GET"))
                .isInstanceOfSatisfying(HttpParseException.class, e -> assertThat(e.status()).isEqualTo(502));
    }

    // --- lengths are plain digits (review item 7) ---

    @ParameterizedTest
    @ValueSource(strings = {"+3", "-0", "-1", "3a", "0x3", "3 3", "3,3", ""})
    void contentLengthThatIsNotPlainDigitsIs400(String length) {
        assertRejected("POST / HTTP/1.1\r\nHost: x\r\nContent-Length: " + length + "\r\n\r\nabc", 400);
    }

    @Test
    void contentLengthTooBigForALongIs413() {
        assertRejected("POST / HTTP/1.1\r\nHost: x\r\nContent-Length: 99999999999999999999\r\n\r\n", 413);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "+3", "0x3", "3g", ""})
    void chunkSizeThatIsNotPlainHexIs400(String size) {
        assertRejected("POST / HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n" + size + "\r\nabc\r\n0\r\n\r\n", 400);
    }

    @Test
    void chunkSizesAcceptUpperAndLowerHexAndExtensions() throws IOException {
        HttpRequest r = HttpParser.parseRequest(stream("POST / HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n"
                + "A\r\n0123456789\r\n"
                + "b;name=value\r\nabcdefghijk\r\n"
                + "0\r\n\r\n"));

        assertThat(r.body()).hasSize(21);
    }

    // --- Host (review item 8) ---

    @Test
    void http11WithoutHostIs400() {
        assertRejected("GET / HTTP/1.1\r\n\r\n", 400);
    }

    @Test
    void twoHostHeadersAre400() {
        assertRejected("GET / HTTP/1.1\r\nHost: a\r\nHost: b\r\n\r\n", 400);
    }

    @Test
    void http10WithoutHostIsAllowed() throws IOException {
        assertThat(HttpParser.parseRequest(stream("GET / HTTP/1.0\r\n\r\n")).version()).isEqualTo("HTTP/1.0");
    }

    @Test
    void hostIsCheckedBeforeInvitingTheBody() {
        var toClient = new ByteArrayOutputStream();

        assertThatThrownBy(() -> HttpParser.parseRequest(stream(
                "POST / HTTP/1.1\r\nExpect: 100-continue\r\nContent-Length: 3\r\n\r\nabc"), toClient))
                .isInstanceOf(HttpParseException.class);
        assertThat(toClient.size()).isZero();                       // no "100 Continue" for a request we reject
    }

    // --- versions, status codes, trailers (small review items) ---

    @ParameterizedTest
    @ValueSource(strings = {"HTTP/2.0", "HTTP/1.2", "HTTP/0.9"})
    void wellFormedButUnsupportedVersionIs505(String version) {
        assertRejected("GET / " + version + "\r\nHost: x\r\n\r\n", 505);
    }

    @ParameterizedTest
    @ValueSource(strings = {"HTTP/1.banana", "HTTP/1", "http/1.1", "HTTP/11.1", "HTTP/1.1x", "HTTP/1.+"})
    void malformedVersionIs400(String version) {
        assertRejected("GET / " + version + "\r\nHost: x\r\n\r\n", 400);
    }

    @ParameterizedTest
    @ValueSource(strings = {"99", "600", "2000", "20", "abc", "+20", "-20"})
    void statusCodeThatIsNotThreeDigitsFrom100To599Is502(String code) {
        assertThatThrownBy(() -> HttpParser.parseResponse(
                stream("HTTP/1.1 " + code + " Something\r\nContent-Length: 0\r\n\r\n"), "GET"))
                .isInstanceOfSatisfying(HttpParseException.class, e -> assertThat(e.status()).isEqualTo(502));
    }

    @Test
    void unsupportedResponseVersionIsReportedAsABadStatusLine() {
        assertThatThrownBy(() -> HttpParser.parseResponse(stream("HTTP/2.0 200 OK\r\n\r\n"), "GET"))
                .isInstanceOfSatisfying(HttpParseException.class, e -> {
                    assertThat(e.status()).isEqualTo(502);
                    assertThat(e.getMessage()).contains("malformed status line");
                });
    }

    @Test
    void http10ResponseAndTheEdgeStatusCodesAreAccepted() throws IOException {
        assertThat(HttpParser.parseResponse(stream("HTTP/1.0 599 Custom\r\nContent-Length: 0\r\n\r\n"), "GET").status())
                .isEqualTo(599);
        assertThat(HttpParser.parseResponse(stream("HTTP/1.1 200 \r\nContent-Length: 0\r\n\r\n"), "GET").status())
                .isEqualTo(200);
    }

    static final String CHUNKED_HI = "POST / HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nhi\r\n0\r\n";

    @Test
    void trailersAreSkipped() throws IOException {
        HttpRequest r = HttpParser.parseRequest(stream(CHUNKED_HI + "X-Checksum: 1\r\nX-Other: 2\r\n\r\n"));

        assertThat(r.body()).asString(StandardCharsets.ISO_8859_1).isEqualTo("hi");
    }

    @Test
    void moreTrailerLinesThanTheHeaderLimitIs431() {
        assertRejected(CHUNKED_HI + "X-T: 1\r\n".repeat(HttpParser.MAX_HEADERS + 1) + "\r\n", 431);
    }
}
