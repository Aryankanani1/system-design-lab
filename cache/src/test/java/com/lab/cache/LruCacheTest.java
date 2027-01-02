package com.lab.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;

class LruCacheTest {

    @Test
    void aMissingKeyIsNull() {
        var cache = new LruCache<String, Integer>(2);

        assertThat(cache.get("a")).isNull();
    }

    @Test
    void returnsWhatWasPut() {
        var cache = new LruCache<String, Integer>(2);
        cache.put("a", 1);

        assertThat(cache.get("a")).isEqualTo(1);
    }

    @Test
    void whenFullTheLeastRecentlyUsedIsEvicted() {
        var cache = new LruCache<String, Integer>(2);
        cache.put("a", 1);
        cache.put("b", 2);

        cache.put("c", 3);                                        // a was used longest ago

        assertThat(cache.get("a")).isNull();
        assertThat(cache.keysMostRecentFirst()).containsExactly("c", "b");
    }

    @Test
    void aGetMakesTheKeyRecentSoSomethingElseIsEvicted() {
        var cache = new LruCache<String, Integer>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.get("a");                                           // now b is the least recently used

        cache.put("c", 3);

        assertThat(cache.get("b")).isNull();
        assertThat(cache.get("a")).isEqualTo(1);
    }

    @Test
    void puttingAnExistingKeyUpdatesItWithoutEvictingAnything() {
        var cache = new LruCache<String, Integer>(2);
        cache.put("a", 1);
        cache.put("b", 2);

        cache.put("a", 10);                                       // full, but no new key

        assertThat(cache.size()).isEqualTo(2);
        assertThat(cache.get("a")).isEqualTo(10);
        assertThat(cache.keysMostRecentFirst()).containsExactly("a", "b");

        cache.put("c", 3);                                        // the update made a recent: b goes
        assertThat(cache.keysMostRecentFirst()).containsExactly("c", "a");
    }

    @Test
    void capacityOneKeepsOnlyTheLastKey() {
        var cache = new LruCache<String, Integer>(1);
        cache.put("a", 1);
        cache.put("b", 2);

        assertThat(cache.get("a")).isNull();
        assertThat(cache.get("b")).isEqualTo(2);
        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    void neverGrowsPastItsCapacityAndKeepsTheNewestKeys() {
        var cache = new LruCache<Integer, Integer>(10);
        for (int i = 0; i < 1_000; i++) {
            cache.put(i, i);
        }

        assertThat(cache.size()).isEqualTo(10);
        assertThat(cache.keysMostRecentFirst()).containsExactly(999, 998, 997, 996, 995, 994, 993, 992, 991, 990);
    }

    @Test
    void clearEmptiesTheCacheAndItStillWorksAfterwards() {
        var cache = new LruCache<String, Integer>(2);
        cache.put("a", 1);
        cache.put("b", 2);

        cache.clear();

        assertThat(cache.size()).isZero();
        assertThat(cache.get("a")).isNull();
        assertThat(cache.keysMostRecentFirst()).isEmpty();
        cache.put("c", 3);
        assertThat(cache.keysMostRecentFirst()).containsExactly("c");
    }

    @Test
    void rejectsACapacityBelowOne() {
        assertThatThrownBy(() -> new LruCache<String, Integer>(0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNullKeysAndValues() {
        var cache = new LruCache<String, Integer>(2);

        assertThatThrownBy(() -> cache.put(null, 1)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> cache.put("a", null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> cache.get(null)).isInstanceOf(NullPointerException.class);
    }

    // Without the lock, concurrent moves tangle the list: nodes get lost or linked twice, and the list and
    // the map stop agreeing. With it, after a storm of random gets and puts, they must agree exactly.
    @Test
    void underConcurrentUseTheListAndTheMapStayInAgreement() {
        var cache = new LruCache<Integer, Integer>(100);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int t = 0; t < 16; t++) {
                executor.execute(() -> {
                    var random = ThreadLocalRandom.current();
                    for (int i = 0; i < 20_000; i++) {
                        int key = random.nextInt(300);
                        if (random.nextBoolean()) {
                            cache.put(key, key * 2);
                        } else {
                            Integer value = cache.get(key);
                            assertThat(value == null || value == key * 2).isTrue();
                        }
                    }
                });
            }
        }

        var keys = cache.keysMostRecentFirst();
        assertThat(keys).hasSize(cache.size());                   // nothing lost or linked twice
        assertThat(new HashSet<>(keys)).hasSize(keys.size());      // no key appears twice
        assertThat(cache.size()).isLessThanOrEqualTo(100);
        keys.forEach(k -> assertThat(cache.get(k)).isEqualTo(k * 2));
    }
}
