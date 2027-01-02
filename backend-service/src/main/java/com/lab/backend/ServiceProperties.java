package com.lab.backend;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings read from application.yml (and overridable with environment variables).
 *
 * @param instanceId        name of this copy of the service, e.g. "backend-1".
 *                          Set with the INSTANCE_ID env var; lets you SEE which copy
 *                          a load balancer picked.
 * @param userCacheCapacity how many users this backend keeps in its in-process LRU cache
 *                          (USER_CACHE_CAPACITY).
 */
@ConfigurationProperties(prefix = "lab")
public record ServiceProperties(String instanceId, int userCacheCapacity) {
}
