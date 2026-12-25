package com.lab.l7.upstream;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class PoolTest {

    final Backend a = new Backend("a", 1);
    final Backend b = new Backend("b", 2);
    final Backend c = new Backend("c", 3);

    @Test
    void candidatesListEveryBackendOnceStartingAtTheStrategysPick() {
        var pool = new Pool("p", List.of(a, b, c));

        assertThat(pool.candidates()).containsExactly(a, b, c);
        assertThat(pool.candidates()).containsExactly(b, c, a);   // the next request starts one further on
        assertThat(pool.candidates()).containsExactly(c, a, b);
        assertThat(pool.candidates()).containsExactly(a, b, c);
    }

    @Test
    void oneRequestAsksTheStrategyOnlyOnce() {
        var pool = new Pool("p", List.of(a, b, c));

        pool.candidates();                                        // request 1 walks a, b, c if it must

        assertThat(pool.candidates().getFirst()).isEqualTo(b);    // request 2 still starts at b
    }

    @Test
    void withOneBackendLeftOutTheOthersShareItsTurnsEvenly() {
        var pool = new Pool("p", List.of(a, b, c));
        List<Backend> healthy = List.of(a, c);                    // b is ejected

        List<Backend> firsts = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            firsts.add(pool.candidates(healthy).getFirst());
        }

        assertThat(firsts).containsExactly(a, c, a, c, a, c);     // not a, c, c, a, c, c
    }

    @Test
    void emptyPoolHasNoCandidates() {
        assertThat(new Pool("p", List.of()).candidates()).isEmpty();
    }
}
