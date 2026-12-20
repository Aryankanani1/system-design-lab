package com.lab.backend;

/**
 * A user as the API returns it. servedBy says which instance answered,
 * so you can watch a load balancer spread requests.
 */
public record User(long id, String name, String email, String servedBy) {
}
