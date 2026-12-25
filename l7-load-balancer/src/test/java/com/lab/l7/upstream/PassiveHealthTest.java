package com.lab.l7.upstream;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class PassiveHealthTest {

    final AtomicLong now = new AtomicLong(-5_000_000_000L);       // nanoTime may be negative; be sure we cope
    final PassiveHealth health = new PassiveHealth(3, Duration.ofSeconds(10), now::get);
    final Backend a = new Backend("a", 1);
    final Backend b = new Backend("b", 2);

    void advance(Duration d) {
        now.addAndGet(d.toNanos());
    }

    void fail(Backend x, int times) {
        for (int i = 0; i < times; i++) {
            health.recordFailure(x);
        }
    }

    @Test
    void ejectedOnlyAfterThreeFailuresInARow() {
        fail(a, 2);
        assertThat(health.isAvailable(a)).isTrue();

        fail(a, 1);
        assertThat(health.isAvailable(a)).isFalse();
    }

    @Test
    void aSuccessResetsTheCount() {
        fail(a, 2);
        health.recordSuccess(a);
        fail(a, 2);

        assertThat(health.isAvailable(a)).isTrue();
    }

    @Test
    void comesBackWhenTheEjectionTimeIsOver() {
        fail(a, 3);

        advance(Duration.ofSeconds(10).minusNanos(1));
        assertThat(health.isAvailable(a)).isFalse();
        advance(Duration.ofNanos(1));
        assertThat(health.isAvailable(a)).isTrue();
    }

    @Test
    void oneFailureAfterComingBackEjectsItAgain() {
        fail(a, 3);
        advance(Duration.ofSeconds(10));

        fail(a, 1);

        assertThat(health.isAvailable(a)).isFalse();
    }

    @Test
    void aSuccessAfterComingBackClearsTheRecord() {
        fail(a, 3);
        advance(Duration.ofSeconds(10));

        health.recordSuccess(a);
        fail(a, 2);

        assertThat(health.isAvailable(a)).isTrue();
    }

    @Test
    void failuresFromRequestsAlreadyInFlightDontExtendTheEjection() {
        fail(a, 3);                                               // ejected until t+10 s
        advance(Duration.ofSeconds(5));
        fail(a, 5);                                               // stragglers that were already sent

        advance(Duration.ofSeconds(5));
        assertThat(health.isAvailable(a)).isTrue();               // still back at t+10 s, not t+15 s
    }

    @Test
    void filterSkipsEjectedBackendsAndKeepsTheOrder() {
        Backend c = new Backend("c", 3);
        fail(b, 3);

        assertThat(health.filter(List.of(a, b, c))).containsExactly(a, c);
    }

    @Test
    void whenEveryBackendIsEjectedFilterTriesThemAll() {
        fail(a, 3);
        fail(b, 3);

        assertThat(health.filter(List.of(b, a))).containsExactly(b, a);   // panic mode
    }

    @Test
    void oneRecordPerHostAndPortWhicheverPoolItCameFrom() {
        fail(new Backend("shared", 9003), 3);                     // failures seen through pool "orders"

        assertThat(health.isAvailable(new Backend("shared", 9003))).isFalse();   // pool "all" sees it too
    }
}
