package com.lab.l7;

// Entry point: accept client connections, parse each HTTP request, forward it to a backend, relay the response.
public class L7LoadBalancer {

    public static void main(String[] args) {
        // TODO: open a ServerSocket, accept in a loop, handle each connection on a virtual thread
    }

    // TODO: handle(Socket client):
    //   - wrap the client's InputStream in ONE BufferedInputStream for the whole connection
    //     (it reads ahead, so it may already hold the start of the next keep-alive request)
    //   - loop: HttpParser.parseRequest(in, out); null means the client closed, so stop
    //   - pick a backend, forward with writeTo, read the reply with HttpParser.parserResponse
    //   - an HttpParseException carries the status to answer with (HttpResponse.plain)
}
