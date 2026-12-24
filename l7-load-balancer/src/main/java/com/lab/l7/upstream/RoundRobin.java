package com.lab.l7.upstream;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

// Hand out backends in turn. Copied from L4; here it runs once per request, not once per connection.
public class RoundRobin implements Strategy {

    private final AtomicInteger next = new AtomicInteger();

    @Override
    public Backend pick(List<Backend> backends) {
        // floorMod, not %: after 2^31 calls getAndIncrement wraps negative, and % would give a negative index
        int i = Math.floorMod(next.getAndIncrement(), backends.size());
        return backends.get(i);
    }
}
