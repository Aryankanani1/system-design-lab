package com.lab.backend;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** How this backend's user cache is doing: hits, misses (each one a Postgres query), hit ratio, size. */
@RestController
public class CacheController {

    public record CacheStats(UserCache.Stats users, String servedBy) {
    }

    private final UserCache users;
    private final String instance;

    public CacheController(UserCache users, ServiceProperties props) {
        this.users = users;
        this.instance = props.instanceId();
    }

    @GetMapping("/cache/stats")
    public CacheStats stats() {
        return new CacheStats(users.stats(), instance);
    }
}
