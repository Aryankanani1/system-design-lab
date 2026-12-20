package com.lab.backend;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings read from application.yml (and overridable with environment variables).
 *
 * @param instanceId   name of this copy of the service, e.g. "backend-1".
 *                     Set with the INSTANCE_ID env var; lets you SEE which copy
 *                     a load balancer picked.
 * @param minDelayMs   lower bound of the artificial delay on /users/{id}
 * @param maxDelayMs   upper bound of that delay. The delay stands in for a slow
 *                     database until Step 3 adds a real one.
 */
@ConfigurationProperties(prefix = "lab")
public record ServiceProperties(String instanceId, long minDelayMs, long maxDelayMs) {

    public ServiceProperties {
        if (minDelayMs < 0 || maxDelayMs < minDelayMs) {
            throw new IllegalArgumentException(
                    "need 0 <= lab.min-delay-ms <= lab.max-delay-ms, got %d and %d"
                            .formatted(minDelayMs, maxDelayMs));
        }
    }
}


