package com.lab.l7.upstream;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

// Passive health checking: no probes, just watching real traffic. A backend that fails maxFails times in
// a row is ejected (skipped) for ejectFor. Then it gets traffic again: one more failure ejects it again
// at once, a success clears its record. Like nginx's max_fails / fail_timeout and Envoy's outlier
// detection. Keyed by Backend (host:port), so a backend in several pools has one shared record.
public final class PassiveHealth {

    private static final class State {
        final AtomicInteger failuresInARow = new AtomicInteger();
        volatile long ejectedUntil = Long.MIN_VALUE;          // on `clock` (nanoTime can be negative)
    }

    private final int maxFails;
    private final long ejectForNanos;
    private final LongSupplier clock;
    private final Map<Backend, State> states = new ConcurrentHashMap<>();

    public PassiveHealth(int maxFails, Duration ejectFor) {
        this(maxFails, ejectFor, System::nanoTime);
    }

    PassiveHealth(int maxFails, Duration ejectFor, LongSupplier clock) {
        this.maxFails = maxFails;
        this.ejectForNanos = ejectFor.toNanos();
        this.clock = clock;
    }

    public boolean isAvailable(Backend b) {
        State s = states.get(b);
        return s == null || clock.getAsLong() >= s.ejectedUntil;
    }

    // The available backends from `candidates`, in the same order. If every one is ejected, all of them:
    // trying a backend that may have recovered beats failing every request (Envoy's "panic mode").
    public List<Backend> filter(List<Backend> candidates) {
        List<Backend> available = candidates.stream().filter(this::isAvailable).toList();
        return available.isEmpty() ? candidates : available;
    }

    public void recordSuccess(Backend b) {
        State s = states.get(b);
        if (s != null && s.failuresInARow.getAndSet(0) >= maxFails) {
            System.err.println(b + " answered again, back in rotation");
        }
    }

    public void recordFailure(Backend b) {
        State s = states.computeIfAbsent(b, k -> new State());
        int failures = s.failuresInARow.incrementAndGet();
        long now = clock.getAsLong();
        // Only on the change from available to ejected: requests already in flight to a backend that
        // was just ejected fail too, and must not keep pushing its return further out.
        if (failures >= maxFails && now >= s.ejectedUntil) {
            s.ejectedUntil = now + ejectForNanos;
            System.err.println(b + " ejected for " + Duration.ofNanos(ejectForNanos).toSeconds()
                    + " s after " + failures + " failures in a row");
        }
    }
}
