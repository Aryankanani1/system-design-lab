package com.lab.l4;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

// Every few seconds, try a TCP connect to each backend and flip its healthy flag.
public class HealthChecker {

    private final List<Backend> backends;

    // Daemon thread: if the accept loop dies, this thread must not keep a useless JVM alive.
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("health-checker").daemon(true).factory());

    HealthChecker(List<Backend> backends) {
        this.backends = backends;
    }

    void start() {
        scheduler.scheduleAtFixedRate(this::checkAll, 0, 5, TimeUnit.SECONDS);
    }

    void checkAll() {
        for (Backend b : backends) {
            // An exception escaping a scheduleAtFixedRate task silently cancels all future runs.
            try {
                boolean up = canConnect(b);
                if (up != b.isHealthy()) {
                    System.err.println(b + (up ? " is UP" : " is DOWN"));
                    b.setHealthy(up);
                }
            } catch (RuntimeException e) {
                System.err.println("health check of " + b + " failed: " + e);
            }
        }
    }

    static boolean canConnect(Backend b) {
        try (var s = new Socket()) {
            s.connect(new InetSocketAddress(b.host(), b.port()), 1000);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
