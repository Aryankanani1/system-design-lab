package com.lab.l7.upstream;

// One upstream server.
public record Backend(String host, int port) {

    // "localhost:9001" -> Backend("localhost", 9001)
    public static Backend parse(String hostPort) {
        int colon = hostPort.lastIndexOf(':');
        if (colon <= 0 || colon == hostPort.length() - 1) {
            throw new IllegalArgumentException("expected host:port, got \"" + hostPort + "\"");
        }
        int port;
        try {
            port = Integer.parseInt(hostPort.substring(colon + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("bad port in \"" + hostPort + "\"");
        }
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("port out of range in \"" + hostPort + "\"");
        }
        return new Backend(hostPort.substring(0, colon), port);
    }

    @Override
    public String toString() {
        return host + ":" + port;
    }
}
