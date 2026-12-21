package com.lab.l7;

import java.util.List;

// A named group of interchangeable backends. Each pool has its own strategy, so traffic to one pool
// never shifts which backend another pool picks next.
record Pool(String name, List<Backend> backends, Strategy strategy) {

    Pool(String name, List<Backend> backends) {
        this(name, List.copyOf(backends), new RoundRobin());
    }

    Backend next() {
        return strategy.pick(backends);
    }

    @Override
    public String toString() {
        return name + " " + backends;
    }
}
