package com.lab.l4;

import java.util.List;

// How the balancer picks a backend for a new connection (round robin, least connections, ...).
// `healthy` is never empty: L4LoadBalancer.handle deals with that case before calling pick.
public interface Strategy {
    Backend pick (List<Backend> healthy);
}
