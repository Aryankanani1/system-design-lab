package com.lab.l4;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

// First strategy: hand out backends in turn, skipping unhealthy ones.
class RoundRobin implements Strategy {

    private final AtomicInteger next = new AtomicInteger();
    @Override
    public Backend pick(List<Backend> healthy) {
        int i = Math.floorMod(next.getAndIncrement(), healthy.size());
        return healthy.get(i);
    }

}

