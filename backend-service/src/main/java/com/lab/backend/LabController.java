package com.lab.backend;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * The three endpoints every later step relies on.
 *
 * The service is STATELESS on purpose: nothing about a client is remembered
 * between requests (the request counter is only for observing traffic). That is
 * what lets a load balancer send any request to any copy.
 */
@RestController
public class LabController {

    private final ServiceProperties props;
    private final String hostname;
    private final Instant startedAt = Instant.now();
    private final AtomicLong requestCount = new AtomicLong();

    public LabController(ServiceProperties props) {
        this.props = props;
        this.hostname = resolveHostname();
    }

    /** Fast endpoint: shows which instance answered. */
    @GetMapping("/hello")
    public Map<String, Object> hello() {
        return Map.of(
                "message", "hello",
                "instance", props.instanceId(),
                "hostname", hostname,
                "requestNumber", requestCount.incrementAndGet(),
                "thread", Thread.currentThread().toString());
    }

    /** Slow endpoint: pretends to read a user from a database. */
    @GetMapping("/users/{id}")
    public ResponseEntity<User> user(@PathVariable long id) throws InterruptedException {
        requestCount.incrementAndGet();
        if (id <= 0) {
            return ResponseEntity.notFound().build();
        }
        simulateSlowDatabase();
        return ResponseEntity.ok(new User(id, "User " + id, "user" + id + "@example.com", props.instanceId()));
    }

    /** Health endpoint for load balancers (Step 2 uses it; Step 1 only checks TCP). */
    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of(
                "status", "UP",
                "instance", props.instanceId(),
                "startedAt", startedAt.toString(),
                "requestsServed", requestCount.get());
    }

    private void simulateSlowDatabase() throws InterruptedException {
        long delay = props.minDelayMs() == props.maxDelayMs()
                ? props.minDelayMs()
                : ThreadLocalRandom.current().nextLong(props.minDelayMs(), props.maxDelayMs() + 1);
        // With virtual threads enabled (see application.yml), sleeping here does not
        // block an OS thread, so thousands of slow requests can wait at once.
        Thread.sleep(delay);
    }

    private static String resolveHostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "unknown";
        }
    }
}
