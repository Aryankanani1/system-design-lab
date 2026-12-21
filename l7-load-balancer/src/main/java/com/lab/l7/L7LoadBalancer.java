package com.lab.l7;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;

// Entry point: accept client connections, parse each HTTP request, forward it to a backend, relay the response.
public class L7LoadBalancer {

    public static void main(String[] args) {
        // TODO: open a ServerSocket, accept in a loop, handle each connection on a virtual thread
    }

    static void handle(Socket client) {
        try (client) {
            // Wrap ONCE per connection, then only ever read from `in`. The raw socket stream costs a
            // system call per byte (the parser reads byte by byte), and a fresh buffer per request would
            // throw away the start of the next keep-alive request that this one already read ahead.
            InputStream in = new BufferedInputStream(client.getInputStream());
            // Same on the way out: writeTo makes two writes (headers, body); buffered, they leave as one.
            OutputStream out = new BufferedOutputStream(client.getOutputStream());
            while (true) {
                HttpRequest req = HttpParser.parseRequest(in, out);   // headers AND body come from `in`
                if (req == null) {
                    break;                                            // the client closed the connection
                }
                // TODO: pick a backend, forward with req.writeTo, read the reply with
                //       HttpParser.parserResponse, write it to `out` and out.flush();
                //       stop if !req.keepAlive() or response.closeAfter();
                //       on HttpParseException answer with HttpResponse.plain(e.status(), ...)
                // Leftover bytes of the next request wait in in's buffer.
            }
        } catch (IOException e) {
            System.err.println("connection failed: " + e.getMessage());
        }
    }
}
