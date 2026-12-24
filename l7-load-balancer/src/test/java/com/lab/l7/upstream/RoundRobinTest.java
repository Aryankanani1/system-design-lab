package com.lab.l7.upstream;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.LongAdder;
import org.junit.jupiter.api.Test;

class RoundRobinTest {

    final Backend a = new Backend("a", 1);
    final Backend b = new Backend("b", 2);
    final Backend c = new Backend("c", 3);

    @Test
    void handsOutBackendsInOrderAndWrapsAround() {
        var rr = new RoundRobin();
        List<Backend> picked = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            picked.add(rr.pick(List.of(a, b, c)));
        }

        assertThat(picked).containsExactly(a, b, c, a, b, c, a);
    }

    @Test
    void spreadsExactlyEvenlyWhenManyThreadsPickAtOnce() {
        var rr = new RoundRobin();
        Map<Backend, LongAdder> counts = new ConcurrentHashMap<>();

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int t = 0; t < 30; t++) {
                executor.execute(() -> {
                    for (int i = 0; i < 1_000; i++) {
                        counts.computeIfAbsent(rr.pick(List.of(a, b, c)), k -> new LongAdder()).increment();
                    }
                });
            }
        }                                                     // close() waits for every task

        // exactly, not roughly: getAndIncrement never hands out the same number twice
        assertThat(counts.get(a).sum()).isEqualTo(10_000);
        assertThat(counts.get(b).sum()).isEqualTo(10_000);
        assertThat(counts.get(c).sum()).isEqualTo(10_000);
    }
}
