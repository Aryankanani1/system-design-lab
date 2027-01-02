package com.lab.backend;

import java.util.Optional;
import java.util.concurrent.atomic.LongAdder;

import com.lab.backend.ShopRepository.User;
import com.lab.cache.LruCache;
import org.springframework.stereotype.Component;

/**
 * Cache-aside in front of the users table: answer from this backend's LRU cache when the user is in it,
 * otherwise ask Postgres and keep the answer. Each backend has its own cache, so the same user can be
 * cached three times, and nothing here notices when the row changes in Postgres (no TTL, no invalidation
 * yet): a cached user stays as it was until it is evicted.
 */
@Component
public class UserCache {

    public record Lookup(Optional<User> user, boolean hit) {
    }

    public record Stats(long hits, long misses, double hitRatio, int size, int capacity) {
    }

    private final ShopRepository repo;
    private final LruCache<Long, User> cache;
    private final LongAdder hits = new LongAdder();
    private final LongAdder misses = new LongAdder();     // every miss is one query to Postgres

    public UserCache(ShopRepository repo, ServiceProperties props) {
        this.repo = repo;
        this.cache = new LruCache<>(props.userCacheCapacity());
    }

    public Lookup find(long id) {
        User cached = cache.get(id);
        if (cached != null) {
            hits.increment();
            return new Lookup(Optional.of(cached), true);
        }
        misses.increment();
        // Two requests that miss on the same user at once both go to Postgres: a tiny stampede.
        Optional<User> fromDb = repo.findUser(id);
        fromDb.ifPresent(u -> cache.put(id, u));          // unknown ids aren't cached (no negative caching)
        return new Lookup(fromDb, false);
    }

    public Stats stats() {
        long h = hits.sum();
        long m = misses.sum();
        return new Stats(h, m, h + m == 0 ? 0 : (double) h / (h + m), cache.size(), cache.capacity());
    }

    public void clear() {
        cache.clear();
        hits.reset();
        misses.reset();
    }
}
