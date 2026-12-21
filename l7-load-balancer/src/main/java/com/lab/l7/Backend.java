package com.lab.l7;

import java.util.Arrays;
import java.util.List;

// One upstream server.
record Backend(String host, int port) {

    // "localhost:9001,localhost:9002" -> two backends
    static List<Backend> parseList(String csv) {
        return Arrays.stream(csv.split(","))
                .map(String::strip)
                .map(hostPort -> {
                    int colon = hostPort.lastIndexOf(':');
                    return new Backend(hostPort.substring(0, colon), Integer.parseInt(hostPort.substring(colon + 1)));
                })
                .toList();
    }

    @Override
    public String toString() {
        return host + ":" + port;
    }
}
