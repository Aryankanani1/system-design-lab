package com.lab.backend;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The two endpoints that need no database: /hello for load balancer tests, /health for health checks.
 * The data endpoints are in UserController, StatsController and OrderController.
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

    /** Health endpoint for load balancers (Step 2 uses it; Step 1 only checks TCP). */
    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of(
                "status", "UP",
                "instance", props.instanceId(),
                "startedAt", startedAt.toString(),
                "requestsServed", requestCount.get());
    }

    private static String resolveHostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "unknown";
        }
    }
}
