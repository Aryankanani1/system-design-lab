package com.lab.l4;

// One upstream server: host, port, and whether the last health check could reach it.
final class Backend {

    private final String host;
    private final int port;

    // Written by the health-check thread, read by every connection thread:
    // volatile makes the write visible to them right away.
    // Starts true so traffic flows before the first check finishes.
    private volatile boolean healthy = true;

    Backend(String host, int port) {
        this.host = host;
        this.port = port;
    }

    String host() { return host; }

    int port() { return port; }

    boolean isHealthy() { return healthy; }

    void setHealthy(boolean healthy) { this.healthy = healthy; }

    @Override
    public String toString() { return host + ":" + port; }
}
