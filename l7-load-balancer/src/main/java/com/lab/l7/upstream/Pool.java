package com.lab.l7.upstream;

import java.util.ArrayList;
import java.util.List;

// A named group of interchangeable backends. Each pool has its own strategy, so traffic to one pool
// never shifts which backend another pool picks next.
public record Pool(String name, List<Backend> backends, Strategy strategy) {

    public Pool(String name, List<Backend> backends) {
        this(name, List.copyOf(backends), new RoundRobin());
    }

    // Every backend once, starting at the strategy's pick: [b2, b3, b1]. The strategy is asked once per
    // request, and a retry walks on to the next backend. Asking again per retry was a bug: other requests
    // move the shared counter in between, so a retry could land on the same dead backend.
    public List<Backend> candidates() {
        return candidates(backends);
    }

    // The same, over `from`: some of this pool's backends, usually the healthy ones. The strategy picks
    // among `from` only, so an ejected backend's share is spread evenly instead of all falling to the
    // backend after it in the list (which would double that one's load).
    public List<Backend> candidates(List<Backend> from) {
        if (from.isEmpty()) {
            return List.of();
        }
        int start = from.indexOf(strategy.pick(from));
        List<Backend> order = new ArrayList<>(from.size());
        for (int i = 0; i < from.size(); i++) {
            order.add(from.get((start + i) % from.size()));
        }
        return order;
    }

    @Override
    public String toString() {
        return name + " " + backends;
    }
}
